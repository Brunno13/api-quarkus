// AQK-7: validate Gradle JUnit XML using the JDK already required by the quality gate.
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

class AqkJUnitSummary {
    record Counts(long tests, long failures, long errors, long skipped) {
        Counts plus(Counts other) {
            return new Counts(Math.addExact(tests, other.tests),
                    Math.addExact(failures, other.failures),
                    Math.addExact(errors, other.errors),
                    Math.addExact(skipped, other.skipped));
        }

        boolean passed() {
            return tests > 0 && failures == 0 && errors == 0 && skipped == 0;
        }
    }

    static long count(Element root, String name) {
        String value = root.getAttribute(name);
        if (!value.matches("[0-9]+")) {
            throw new IllegalArgumentException("invalid or missing JUnit counter");
        }
        return Long.parseLong(value);
    }

    static Counts read(InputStream input, boolean identity) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        var parser = factory.newDocumentBuilder();
        // Do not print report contents or parser diagnostics that may contain test data.
        parser.setErrorHandler(new DefaultHandler() {
            @Override public void error(SAXParseException e) throws SAXException { throw e; }
            @Override public void fatalError(SAXParseException e) throws SAXException { throw e; }
        });
        Element root = parser.parse(input).getDocumentElement();
        if (!"testsuite".equals(root.getTagName())) {
            throw new IllegalArgumentException("unexpected JUnit root");
        }
        // The API retains its existing skip policy; the identity tool forbids skips.
        var counts = new Counts(count(root, "tests"), count(root, "failures"),
                count(root, "errors"), identity ? count(root, "skipped") : 0);
        long unsuccessful = Math.addExact(counts.failures(), counts.errors());
        unsuccessful = Math.addExact(unsuccessful, counts.skipped());
        if (unsuccessful > counts.tests()) {
            throw new IllegalArgumentException("inconsistent JUnit counters");
        }
        return counts;
    }

    static boolean summarize(Path directory, String prefix) throws Exception {
        Counts total = new Counts(0, 0, 0, 0);
        int files = 0;
        try (var reports = Files.newDirectoryStream(directory, "TEST-*.xml")) {
            for (Path report : reports) {
                try (var input = Files.newInputStream(report)) {
                    total = total.plus(read(input, !prefix.isEmpty()));
                }
                files++;
            }
        }
        if (files == 0) {
            System.err.println(prefix + "TEST_REPORT=FAIL (no JUnit XML files)");
            return false;
        }
        System.out.println(prefix + "JUNIT_XML_FILES=" + files);
        System.out.printf("%sJUNIT_TESTS=%d FAILURES=%d ERRORS=%d%n",
                prefix, total.tests(), total.failures(), total.errors());
        if (!prefix.isEmpty()) {
            System.out.println(prefix + "JUNIT_SKIPPED=" + total.skipped());
        }
        System.out.println(prefix + "TEST_REPORT=" + (total.passed() ? "PASS" : "FAIL"));
        return total.passed();
    }

    static void expect(String xml, boolean identity, boolean expected) throws Exception {
        boolean actual;
        try (var input = new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8))) {
            actual = read(input, identity).passed();
        } catch (SAXException | IllegalArgumentException | ArithmeticException e) {
            actual = false;
        }
        if (actual != expected) {
            throw new IllegalStateException("JUnit summary self-test failed");
        }
    }

    static void selfTest() throws Exception {
        String valid = "<testsuite tests=\"1\" failures=\"0\" errors=\"0\" skipped=\"0\"/>";
        String missingSkip = valid.replace(" skipped=\"0\"", "");
        expect(valid, true, true);
        expect(valid, false, true);
        expect(missingSkip, true, false);
        expect(missingSkip, false, true);
        expect(missingSkip.replace("/>", "><system-out>skipped=\"0\"</system-out></testsuite>"), true, false);
        expect(valid.replace(" failures=\"0\"", ""), true, false);
        expect(valid.replace(" errors=\"0\"", ""), true, false);
        expect(valid.replace(" tests=\"1\"", ""), true, false);
        expect(valid.replace(" failures=\"0\"", ""), false, false);
        expect(valid.replace(" errors=\"0\"", ""), false, false);
        expect(valid + "<broken>", true, false);
        expect(valid.replace("testsuite", "other"), true, false);
        expect("<!DOCTYPE testsuite [<!ENTITY x '0'>]>" + valid, true, false);
        expect(valid.replace("tests=\"1\"", "tests=\"0\""), true, false);
        expect(valid.replace("failures=\"0\"", "failures=\"1\""), true, false);
        expect(valid.replace("errors=\"0\"", "errors=\"1\""), true, false);
        expect(valid.replace("skipped=\"0\"", "skipped=\"1\""), true, false);
        expect(valid.replace("skipped=\"0\"", "skipped=\"1\""), false, true);
        expect(valid.replace("tests=\"1\"", "tests=\"-1\""), true, false);
        expect(valid.replace("tests=\"1\"", "tests=\"999999999999999999999\""), true, false);
        expect(valid.replace("tests=\"1\"", "tests=\"01\""), true, true);
        System.out.println("AQK7_JUNIT_SUMMARY_SELFTEST=PASS");
    }

    public static void main(String[] args) {
        String prefix = args.length == 2 ? args[1] : "";
        boolean selfTest = args.length == 1 && "--self-test".equals(args[0]);
        try {
            if (selfTest) {
                selfTest();
            } else if (args.length != 2 || !summarize(Path.of(args[0]), prefix)) {
                System.exit(1);
            }
        } catch (Exception e) {
            System.err.println(selfTest ? "AQK7_JUNIT_SUMMARY_SELFTEST=FAIL"
                    : prefix + "TEST_REPORT=FAIL (invalid or unreadable JUnit XML)");
            System.exit(1);
        }
    }
}
