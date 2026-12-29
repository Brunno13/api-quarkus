package br.com.brunno.shared.http

import io.netty.util.NetUtil
import io.quarkus.runtime.LaunchMode
import io.quarkus.runtime.Startup
import io.quarkus.vertx.http.runtime.VertxHttpConfig
import jakarta.inject.Singleton
import org.eclipse.microprofile.config.Config
import java.net.URI
import java.net.URISyntaxException

/** Validate the effective Quarkus settings before accepting traffic. Quarkus handles the headers. */
@Startup
@Singleton
class HttpSecurityPolicy(
    http: VertxHttpConfig,
    config: Config,
) {
    init {
        val proxy = http.proxy()
        require(!proxy.useProxyProtocol()) { "PROXY protocol is not supported" }
        if (proxy.proxyAddressForwarding()) {
            require(!proxy.allowForwarded() && proxy.allowXForwarded().orElse(false)) {
                "Only X-Forwarded proxy headers are supported"
            }
            require(!proxy.enableForwardedHost() && !proxy.enableForwardedPrefix()) {
                "Forwarded host and prefix must be disabled"
            }
            val trusted = config.getOptionalValues("quarkus.http.proxy.trusted-proxies", String::class.java)
            require(proxy.trustedProxies().isPresent && proxy.trustedProxy().isEmpty()) {
                "Forwarding requires a trusted proxy IP list"
            }
            validateProxies(trusted.orElse(emptyList()))
        }

        val cors = http.cors()
        require(cors.enabled() && !cors.accessControlAllowCredentials().orElse(true)) {
            "CORS filtering must be enabled with credentials disabled"
        }
        require(cors.methods().orElse(emptyList()).toSet() == setOf("GET", "POST", "PUT", "DELETE")) {
            "CORS methods must match the API contract"
        }
        val expectedHeaders = setOf("Authorization", "Content-Type", "Accept-Language")
        require(cors.headers().orElse(emptyList()).toSet() == expectedHeaders) {
            "CORS request headers must match the API contract"
        }
        require(cors.exposedHeaders().orElse(emptyList()).toSet() == setOf("Retry-After", "Content-Language")) {
            "CORS must expose only Retry-After and Content-Language"
        }
        val production = LaunchMode.current() == LaunchMode.NORMAL
        cors.origins().orElse(emptyList()).forEach { validateOrigin(it, production) }
    }

    internal companion object {
        private const val MAX_PORT = 65535

        fun validateProxies(entries: List<String>) {
            require(entries.isNotEmpty() && entries.all(::isProxyAddress)) {
                "Forwarding requires explicit trusted proxy IPs or restricted CIDRs"
            }
        }

        private fun isProxyAddress(entry: String): Boolean {
            val literal = entry.substringBefore('/')
            val address = NetUtil.createByteArrayFromIpAddressString(literal) ?: return false
            val bits = address.size * Byte.SIZE_BITS
            val prefix = entry.substringAfter('/', bits.toString()).toIntOrNull()
            return '%' !in literal && '[' !in literal && prefix != null && prefix in 1..bits
        }

        fun validateOrigin(
            value: String,
            production: Boolean,
        ) {
            val message = "CORS requires exact web origins and HTTPS in production"
            val uri =
                try {
                    URI(value)
                } catch (_: URISyntaxException) {
                    throw IllegalArgumentException(message)
                }
            require(uri.scheme == "https" || (!production && uri.scheme == "http")) { message }
            require(uri.host != null && '%' !in value && (uri.port == -1 || uri.port in 1..MAX_PORT)) { message }
            val port = if (uri.port == -1) "" else ":${uri.port}"
            require(value == "${uri.scheme}://${uri.host}$port") { message }
        }
    }
}
