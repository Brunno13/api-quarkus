FROM python:3.13-bookworm
COPY --chmod=0444 aqk8_release.py aqk9_oci.py aqk9_registry.py aqk9_release.py publisher.json /opt/aqk/
# A capability-free process needs search permission on both parent directories.
RUN chmod 0755 /opt && chmod 0555 /opt/aqk
ENTRYPOINT ["/usr/local/bin/python3", "-I", "-B", "/opt/aqk/aqk8_release.py"]
CMD []
