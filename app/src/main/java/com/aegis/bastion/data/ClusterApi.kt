package com.aegis.bastion.data

import com.aegis.bastion.model.ActionResponse
import com.aegis.bastion.model.DashboardResponse
import com.aegis.bastion.model.DrainRequest
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

/**
 * mgmt01 FastAPI gateway. Paths are relative on purpose so a base URL with a
 * path prefix (https://mgmt01.tailnet.ts.net/cluster/) keeps working.
 */
interface ClusterApi {

    @GET("api/v1/dashboard")
    suspend fun dashboard(): Response<DashboardResponse>

    @POST("api/v1/nodes/{name}/drain")
    suspend fun drain(
        @Path("name") node: String,
        @Body body: DrainRequest,
    ): Response<ActionResponse>

    @POST("api/v1/nodes/{name}/resume")
    suspend fun resume(@Path("name") node: String): Response<ActionResponse>

    @POST("api/v1/nodes/{name}/reboot")
    suspend fun reboot(@Path("name") node: String): Response<ActionResponse>

    /** Wake-on-LAN magic packet to a powered-off compute node. */
    @POST("api/v1/nodes/{name}/wol")
    suspend fun wol(@Path("name") node: String): Response<ActionResponse>

    @DELETE("api/v1/jobs/{job_id}")
    suspend fun cancelJob(@Path("job_id") jobId: String): Response<ActionResponse>
}
