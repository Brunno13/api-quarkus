package br.com.brunno.shared.health

import jakarta.ws.rs.GET
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
import jakarta.ws.rs.core.MediaType
import org.eclipse.microprofile.config.inject.ConfigProperty

@Path("/status")
class StatusResource(
    @ConfigProperty(name = "quarkus.application.name") private val applicationName: String,
) {
    @GET
    @Produces(MediaType.APPLICATION_JSON)
    fun status(): StatusResponse =
        StatusResponse(
            name = applicationName,
            status = "UP",
        )
}

data class StatusResponse(
    val name: String,
    val status: String,
)
