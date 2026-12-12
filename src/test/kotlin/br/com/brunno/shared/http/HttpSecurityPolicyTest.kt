package br.com.brunno.shared.http

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class HttpSecurityPolicyTest {
    @Test
    fun `trust is limited to literal addresses and restricted networks`() {
        HttpSecurityPolicy.validateProxies(listOf("192.0.2.10", "192.0.2.0/24", "2001:db8::1", "2001:db8::/64"))
        assertThrows(IllegalArgumentException::class.java) { HttpSecurityPolicy.validateProxies(emptyList()) }
        for (entry in listOf("", "*", "proxy.example.test", "0.0.0.0/0", "::/0", "192.0.2.0/33", "::/129", "::/x")) {
            assertThrows(IllegalArgumentException::class.java) {
                HttpSecurityPolicy.validateProxies(listOf("192.0.2.1", entry))
            }
        }
    }

    @Test
    fun `only development and tests allow explicit HTTP origins`() {
        HttpSecurityPolicy.validateOrigin("http://localhost:5173", production = false)
        HttpSecurityPolicy.validateOrigin("https://app.example.test", production = true)
        HttpSecurityPolicy.validateOrigin("https://app.example.test:8443", production = true)
        assertThrows(IllegalArgumentException::class.java) {
            HttpSecurityPolicy.validateOrigin("http://localhost:5173", production = true)
        }
    }

    @Test
    fun `reject patterns and URLs with non-origin components`() {
        val invalid =
            listOf(
                "*",
                "null",
                "/.*/",
                "https://*.example.test",
                "https://app.example.test/",
                "https://app.example.test?x=1",
                "https://app.example.test#fragment",
                "https://user@app.example.test",
                "https://app.example.test:65536",
                "https://app example.test",
            )
        for (value in invalid) {
            assertThrows(IllegalArgumentException::class.java) {
                HttpSecurityPolicy.validateOrigin(value, production = false)
            }
        }
    }
}
