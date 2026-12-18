package com.aegis.bastion.data

import com.aegis.bastion.model.ActionResponse
import com.aegis.bastion.model.DashboardResponse
import com.aegis.bastion.model.DrainRequest
import com.aegis.bastion.model.HistoryResponse
import com.aegis.bastion.model.JobDetail
import com.aegis.bastion.model.JobOutput
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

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

    // --- job history (sacct); slower than the dashboard, served by the slow client ---

    @GET("api/v1/jobs/history")
    suspend fun history(
        @Query("days") days: Int,
        @Query("state") state: String?,
        @Query("user") user: String?,
        @Query("limit") limit: Int,
    ): Response<HistoryResponse>

    @GET("api/v1/jobs/{job_id}")
    suspend fun jobDetail(@Path("job_id") jobId: String): Response<JobDetail>

    @GET("api/v1/jobs/{job_id}/output")
    suspend fun jobOutput(
        @Path("job_id") jobId: String,
        @Query("stream") stream: String,
        @Query("max_kb") maxKb: Int,
    ): Response<JobOutput>
}
