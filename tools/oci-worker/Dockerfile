FROM python:3.13-bookworm
COPY --chmod=0555 docker /usr/bin/docker
COPY --chmod=0555 docker-buildx /usr/libexec/docker/cli-plugins/docker-buildx
COPY --chmod=0444 aqk8_jvm.py aqk8_release.py aqk9_worker.py aqk9_oci.py aqk9_oci_e2e.py aqk9_build.py publisher.json /opt/aqk/
COPY assets/ /opt/aqk/assets/
RUN chmod 0755 /opt && chmod 0555 /opt/aqk && chmod -R a=rX /opt/aqk/assets \
    && docker --version && docker buildx version && findmnt --version
ENTRYPOINT ["/usr/local/bin/python3", "-I", "-B", "/opt/aqk/aqk9_worker.py"]
CMD []
