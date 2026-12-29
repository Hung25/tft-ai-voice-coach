package com.tftcoach.app.data.remote.sync

import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Url

/**
 * Retrofit endpoint for downloading configurable `tft_patch_data.json` snapshots
 * (e.g., CommunityDragon or GitHub Raw) without bundling static assets into the APK.
 */
interface TftMetaApiService {

    @GET
    suspend fun downloadPatchJson(@Url url: String): Response<ResponseBody>
}
