package com.example.shoplookup

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class ProductInfo(
    val barcode: String,
    val productCode: String,
    val productName: String,
    val stock: String,
    val lastPrice: String
)

object ProductLookupClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    suspend fun fetchProduct(baseUrl: String, barcode: String): Result<ProductInfo> =
        withContext(Dispatchers.IO) {
            try {
                val cleanBase = baseUrl.trim().trimEnd('/')
                val encodedBarcode = URLEncoder.encode(barcode.trim(), "UTF-8")
                val url = "$cleanBase/lookup?barcode=$encodedBarcode"

                val request = Request.Builder()
                    .url(url)
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    val bodyText = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val detail = try {
                            JSONObject(bodyText).optString("detail", "خطا در دریافت اطلاعات کالا")
                        } catch (_: Exception) {
                            "خطا در دریافت اطلاعات کالا"
                        }
                        return@withContext Result.failure(Exception(detail))
                    }

                    val json = JSONObject(bodyText)
                    Result.success(
                        ProductInfo(
                            barcode = json.optString("barcode", barcode),
                            productCode = json.optString("product_code", "-"),
                            productName = json.optString("product_name", "-"),
                            stock = json.optString("stock", "0"),
                            lastPrice = json.optString("last_price", "0")
                        )
                    )
                }
            } catch (e: Exception) {
                Result.failure(Exception("عدم دسترسی به سرور فروشگاه: ${e.message}"))
            }
        }
}
