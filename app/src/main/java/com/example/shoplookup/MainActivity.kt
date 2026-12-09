package com.example.shoplookup

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

data class ProductInfo(
    val barcode: String,
    val productCode: String,
    val productName: String,
    val stock: String,
    val lastPrice: String,
    val scannedAt: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                ShopLookupScreen()
            }
        }
    }
}

private fun cleanServerIp(rawInput: String): String {
    return rawInput
        .trim()
        .removePrefix("http://")
        .removePrefix("https://")
        .substringBefore("/")
        .substringBefore(":")
        .trim()
}

private fun buildServerBaseUrl(rawInput: String): String {
    val ip = cleanServerIp(rawInput)
    return "http://$ip:8000"
}

@Composable
fun ShopLookupScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("shop_prefs", Context.MODE_PRIVATE) }

    var serverIp by remember { mutableStateOf(prefs.getString("server_ip", "192.168.1.50") ?: "192.168.1.50") }
    var connectionStatusText by remember { mutableStateOf("") }
    var connectionStatusOk by remember { mutableStateOf<Boolean?>(null) }
    var isTestingConnection by remember { mutableStateOf(false) }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasCameraPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasCameraPermission) {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var currentProduct by remember { mutableStateOf<ProductInfo?>(null) }
    var lookupError by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }
    var lastScannedBarcode by remember { mutableStateOf("") }
    var lastScanTime by remember { mutableLongStateOf(0L) }

    val scannedProducts = remember { mutableStateListOf<ProductInfo>() }

    fun fetchProduct(barcode: String) {
        val cleanIp = cleanServerIp(serverIp)
        if (cleanIp.isBlank()) {
            lookupError = "ابتدا آدرس IP سرور را وارد و ذخیره کنید."
            return
        }

        scope.launch {
            isLoading = true
            lookupError = null
            try {
                val baseUrl = buildServerBaseUrl(cleanIp)
                val encoded = URLEncoder.encode(barcode.trim(), "UTF-8")
                val result = withContext(Dispatchers.IO) {
                    val url = URL("$baseUrl/lookup?barcode=$encoded")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 4000
                        readTimeout = 4000
                    }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
                    conn.disconnect()
                    Pair(code, body)
                }

                if (result.first == 200) {
                    val json = JSONObject(result.second)
                    val timeNow = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                    val item = ProductInfo(
                        barcode = json.optString("barcode", barcode),
                        productCode = json.optString("product_code", "-"),
                        productName = json.optString("product_name", "-"),
                        stock = json.optString("stock", "0"),
                        lastPrice = json.optString("last_price", "0"),
                        scannedAt = timeNow
                    )
                    currentProduct = item
                    val existingIndex = scannedProducts.indexOfFirst { it.barcode == item.barcode }
                    if (existingIndex >= 0) {
                        scannedProducts[existingIndex] = item
                    } else {
                        scannedProducts.add(0, item)
                    }
                } else {
                    val detail = try {
                        JSONObject(result.second).optString("detail", "کالا یافت نشد.")
                    } catch (_: Exception) {
                        "کالایی با بارکد $barcode یافت نشد (کد ${result.first})."
                    }
                    lookupError = detail
                }
            } catch (e: Exception) {
                lookupError = "خطا در ارتباط با سرور ($cleanIp): اتصال شبکه را بررسی کنید."
            } finally {
                isLoading = false
            }
        }
    }

    fun testServerConnection() {
        val cleanIp = cleanServerIp(serverIp)
        if (cleanIp.isBlank()) {
            connectionStatusOk = false
            connectionStatusText = "لطفاً آدرس IP سرور را وارد کنید."
            return
        }
        prefs.edit().putString("server_ip", cleanIp).apply()
        serverIp = cleanIp

        scope.launch {
            isTestingConnection = true
            connectionStatusText = "در حال تست اتصال به $cleanIp ..."
            connectionStatusOk = null
            val ok = withContext(Dispatchers.IO) {
                try {
                    val url = URL("${buildServerBaseUrl(cleanIp)}/lookup?barcode=ping")
                    val conn = (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 3000
                        readTimeout = 3000
                    }
                    val code = conn.responseCode
                    conn.disconnect()
                    code in 200..499
                } catch (_: Exception) {
                    false
                }
            }
            isTestingConnection = false
            connectionStatusOk = ok
            connectionStatusText = if (ok) {
                "اتصال به سرور ($cleanIp) با موفقیت برقرار شد."
            } else {
                "عدم ارتباط با سرور ($cleanIp). اتصال Wi-Fi و اجرای سرور را بررسی کنید."
            }
        }
    }

    val lightGrayBg = Color(0xFFF2F4F7)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(lightGrayBg)
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // سربرگ و لوگوها
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Image(
                    painter = painterResource(id = R.drawable.logo_hamsayeh),
                    contentDescription = "همسایه آریا",
                    modifier = Modifier.size(44.dp)
                )
                Text(
                    text = "استعلام بارکد فروشگاه همسایه آریا",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
                Image(
                    painter = painterResource(id = R.drawable.logo_shirin_asal),
                    contentDescription = "شیرین عسل",
                    modifier = Modifier.size(44.dp)
                )
            }
        }

        // تنظیمات IP سرور و دکمه تست اتصال (بدون فیلد پورت)
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "آدرس IP سرور فروشگاه",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
                OutlinedTextField(
                    value = serverIp,
                    onValueChange = { serverIp = it },
                    singleLine = true,
                    placeholder = { Text("مثلاً 192.168.1.50") },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val cleanIp = cleanServerIp(serverIp)
                            serverIp = cleanIp
                            prefs.edit().putString("server_ip", cleanIp).apply()
                            Toast.makeText(context, "IP سرور ذخیره شد", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("ذخیره IP")
                    }
                    OutlinedButton(
                        onClick = { testServerConnection() },
                        enabled = !isTestingConnection,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isTestingConnection) "در حال تست..." else "تست اتصال")
                    }
                }

                if (connectionStatusText.isNotEmpty()) {
                    val statusColor = when (connectionStatusOk) {
                        true -> Color(0xFF1B7F37)
                        false -> Color(0xFFC62828)
                        null -> Color(0xFF475467)
                    }
                    Text(
                        text = connectionStatusText,
                        color = statusColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
        }

        // کادر اسکنر کوچک‌تر (ارتفاع 180dp)
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "اسکن بارکد کالا",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
                if (hasCameraPermission) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.82f)
                            .height(180.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .border(2.dp, Color(0xFF1976D2), RoundedCornerShape(12.dp))
                    ) {
                        BarcodeCameraPreview(
                            onBarcodeDetected = { code ->
                                val now = System.currentTimeMillis()
                                if (code != lastScannedBarcode || now - lastScanTime > 2500L) {
                                    lastScannedBarcode = code
                                    lastScanTime = now
                                    fetchProduct(code)
                                }
                            }
                        )
                    }
                } else {
                    Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                        Text("اجازه دسترسی به دوربین")
                    }
                }
            }
        }

        // نمایش نتیجه استعلام
        if (isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        lookupError?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFEBEE)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = err,
                    color = Color(0xFFB71C1C),
                    modifier = Modifier.padding(12.dp),
                    fontSize = 13.sp
                )
            }
        }

        currentProduct?.let { prod ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = prod.productName,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                        color = Color(0xFF101828)
                    )
                    HorizontalDivider()
                    InfoRow("بارکد:", prod.barcode)
                    InfoRow("کد کالا:", prod.productCode)
                    InfoRow("موجودی سیستمی:", prod.stock)
                    InfoRow("آخرین قیمت:", prod.lastPrice)
                }
            }
        }

        // ذخیره و دانلود فایل همه محصولات اسکن‌شده
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "تعداد کالاهای ثبت‌شده در این نشست: ${scannedProducts.size}",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { exportProductsToDownloads(context, scannedProducts) },
                        enabled = scannedProducts.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("دانلود فایل محصولات (CSV)")
                    }
                    OutlinedButton(
                        onClick = {
                            scannedProducts.clear()
                            currentProduct = null
                        },
                        enabled = scannedProducts.isNotEmpty()
                    ) {
                        Text("پاک کردن لیست")
                    }
                }
            }
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, color = Color(0xFF475467), fontSize = 13.sp)
        Text(text = value, fontWeight = FontWeight.Bold, color = Color(0xFF101828), fontSize = 14.sp)
    }
}

private fun exportProductsToDownloads(context: Context, items: List<ProductInfo>) {
    if (items.isEmpty()) return
    try {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "scanned_products_$timestamp.csv"
        val sb = StringBuilder()
        // UTF-8 BOM برای نمایش صحیح حروف فارسی در اکسل
        sb.append('\uFEFF')
        sb.append("barcode,product_code,product_name,stock,last_price,scanned_at\n")
        for (item in items) {
            val safeName = "\"${item.productName.replace("\"", "\"\"")}\""
            sb.append("${item.barcode},${item.productCode},$safeName,${item.stock},${item.lastPrice},${item.scannedAt}\n")
        }
        val bytes = sb.toString().toByteArray(Charsets.UTF_8)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            if (uri != null) {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(bytes)
                }
            }
        } else {
            val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!downloadsDir.exists()) downloadsDir.mkdirs()
            val outFile = File(downloadsDir, fileName)
            FileOutputStream(outFile).use { it.write(bytes) }
        }

        Toast.makeText(
            context,
            "فایل $fileName در پوشه Downloads ذخیره شد.",
            Toast.LENGTH_LONG
        ).show()
    } catch (e: Exception) {
        Toast.makeText(
            context,
            "خطا در ذخیره فایل: ${e.message}",
            Toast.LENGTH_LONG
        ).show()
    }
}

@Composable
fun BarcodeCameraPreview(onBarcodeDetected: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val cameraExecutor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose { cameraExecutor.shutdown() }
    }

    AndroidView(
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            cameraProviderFuture.addListener({
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val scanner = BarcodeScanning.getClient()
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1280, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                    val mediaImage = imageProxy.image
                    if (mediaImage != null) {
                        val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
                        scanner.process(image)
                            .addOnSuccessListener { barcodes ->
                                barcodes.firstOrNull()?.rawValue?.let { raw ->
                                    if (raw.isNotBlank()) onBarcodeDetected(raw)
                                }
                            }
                            .addOnCompleteListener { imageProxy.close() }
                    } else {
                        imageProxy.close()
                    }
                }

                try {
                    cameraProvider.unbindAll()
                    cameraProvider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis
                    )
                } catch (_: Exception) {
                }
            }, ContextCompat.getMainExecutor(ctx))
            previewView
        },
        modifier = Modifier.fillMaxSize()
    )
}
