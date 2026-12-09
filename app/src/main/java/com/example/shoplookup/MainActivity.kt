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
import androidx.compose.foundation.shape.CircleShape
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

data class ScannedProductItem(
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
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = Color(0xFFECEFF4)
                ) {
                    ShopLookupScreen()
                }
            }
        }
    }
}

private fun extractCleanIp(raw: String): String {
    return raw
        .trim()
        .removePrefix("http://")
        .removePrefix("https://")
        .substringBefore("/")
        .substringBefore(":")
        .trim()
}

private fun serverUrl(ip: String): String = "http://${extractCleanIp(ip)}:8000"

@Composable
fun ShopLookupScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("shop_lookup_prefs", Context.MODE_PRIVATE) }

    var serverIp by remember {
        mutableStateOf(prefs.getString("saved_server_ip", "192.168.1.50") ?: "192.168.1.50")
    }
    var statusMessage by remember { mutableStateOf("هنوز اتصال تست نشده است") }
    var isConnected by remember { mutableStateOf<Boolean?>(null) }
    var isTesting by remember { mutableStateOf(false) }

    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        cameraGranted = granted
    }

    LaunchedEffect(Unit) {
        if (!cameraGranted) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    var activeProduct by remember { mutableStateOf<ScannedProductItem?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isQuerying by remember { mutableStateOf(false) }
    var lastBarcode by remember { mutableStateOf("") }
    var lastScanMillis by remember { mutableLongStateOf(0L) }

    val savedList = remember { mutableStateListOf<ScannedProductItem>() }

    fun saveIpOnly() {
        val clean = extractCleanIp(serverIp)
        serverIp = clean
        prefs.edit().putString("saved_server_ip", clean).apply()
        Toast.makeText(context, "IP ذخیره شد", Toast.LENGTH_SHORT).show()
    }

    fun runConnectionCheck() {
        val clean = extractCleanIp(serverIp)
        if (clean.isEmpty()) {
            isConnected = false
            statusMessage = "IP سرور خالی است"
            return
        }
        serverIp = clean
        prefs.edit().putString("saved_server_ip", clean).apply()

        scope.launch {
            isTesting = true
            isConnected = null
            statusMessage = "در حال بررسی ارتباط با $clean ..."
            val reachable = withContext(Dispatchers.IO) {
                try {
                    val conn = (URL("${serverUrl(clean)}/lookup?barcode=0").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 2500
                        readTimeout = 2500
                    }
                    val code = conn.responseCode
                    conn.disconnect()
                    code in 200..499
                } catch (_: Exception) {
                    false
                }
            }
            isTesting = false
            isConnected = reachable
            statusMessage = if (reachable) {
                "متصل به سرور ($clean)"
            } else {
                "قطع / عدم دسترسی به $clean"
            }
        }
    }

    fun lookupBarcode(code: String) {
        val clean = extractCleanIp(serverIp)
        if (clean.isEmpty()) {
            errorMessage = "لطفاً ابتدا IP سرور را وارد کنید."
            return
        }
        scope.launch {
            isQuerying = true
            errorMessage = null
            try {
                val encoded = URLEncoder.encode(code.trim(), "UTF-8")
                val response = withContext(Dispatchers.IO) {
                    val conn = (URL("${serverUrl(clean)}/lookup?barcode=$encoded").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 4000
                        readTimeout = 4000
                    }
                    val status = conn.responseCode
                    val body = (if (status in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() } ?: ""
                    conn.disconnect()
                    status to body
                }

                if (response.first == 200) {
                    val obj = JSONObject(response.second)
                    val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                    val item = ScannedProductItem(
                        barcode = obj.optString("barcode", code),
                        productCode = obj.optString("product_code", "-"),
                        productName = obj.optString("product_name", "-"),
                        stock = obj.optString("stock", "0"),
                        lastPrice = obj.optString("last_price", "0"),
                        scannedAt = stamp
                    )
                    activeProduct = item
                    val idx = savedList.indexOfFirst { it.barcode == item.barcode }
                    if (idx >= 0) savedList[idx] = item else savedList.add(0, item)
                } else {
                    errorMessage = try {
                        JSONObject(response.second).optString("detail", "کالا پیدا نشد.")
                    } catch (_: Exception) {
                        "کالا پیدا نشد (${response.first})"
                    }
                }
            } catch (_: Exception) {
                errorMessage = "خطا در دریافت اطلاعات از $clean"
            } finally {
                isQuerying = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFECEFF4))
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // سربرگ
        Surface(
            color = Color.White,
            shape = RoundedCornerShape(12.dp),
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Image(
                    painter = painterResource(id = R.drawable.logo_hamsayeh),
                    contentDescription = "همسایه آریا",
                    modifier = Modifier.size(38.dp)
                )
                Text(
                    text = "همسایه آریا | استعلام کالا",
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
                Image(
                    painter = painterResource(id = R.drawable.logo_shirin_asal),
                    contentDescription = "شیرین عسل",
                    modifier = Modifier.size(38.dp)
                )
            }
        }

        // کارت IP و تست اتصال (بدون فیلد پورت)
        Surface(
            color = Color.White,
            shape = RoundedCornerShape(12.dp),
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = serverIp,
                    onValueChange = { serverIp = it },
                    label = { Text("IP سرور") },
                    placeholder = { Text("192.168.1.50") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { saveIpOnly() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("ذخیره IP")
                    }
                    Button(
                        onClick = { runConnectionCheck() },
                        enabled = !isTesting,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF00695C)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (isTesting) "در حال تست..." else "تست اتصال")
                    }
                }

                // نشانگر وضعیت اتصال
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val dotColor = when (isConnected) {
                        true -> Color(0xFF2E7D32)
                        false -> Color(0xFFC62828)
                        null -> Color(0xFF9E9E9E)
                    }
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Text(
                        text = statusMessage,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = Color(0xFF263238)
                    )
                }
            }
        }

        // کادر اسکنر کوچک‌تر (130dp)
        Surface(
            color = Color.White,
            shape = RoundedCornerShape(12.dp),
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "اسکنر بارکد",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF37474F)
                )
                if (cameraGranted) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.75f)
                            .height(130.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(1.5.dp, Color(0xFF1565C0), RoundedCornerShape(10.dp))
                    ) {
                        ScannerView(
                            onScan = { detected ->
                                val now = System.currentTimeMillis()
                                if (detected != lastBarcode || now - lastScanMillis > 2500L) {
                                    lastBarcode = detected
                                    lastScanMillis = now
                                    lookupBarcode(detected)
                                }
                            }
                        )
                    }
                } else {
                    Button(onClick = { cameraPermissionLauncher.launch(Manifest.permission.CAMERA) }) {
                        Text("فعال‌سازی دوربین")
                    }
                }
            }
        }

        if (isQuerying) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        errorMessage?.let { msg ->
            Surface(
                color = Color(0xFFFFEBEE),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = msg,
                    color = Color(0xFFB71C1C),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        activeProduct?.let { p ->
            Surface(
                color = Color.White,
                shape = RoundedCornerShape(12.dp),
                shadowElevation = 1.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = p.productName,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = Color(0xFF111827)
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("بارکد:", color = Color(0xFF6B7280), fontSize = 12.sp)
                        Text(p.barcode, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("کد کالا:", color = Color(0xFF6B7280), fontSize = 12.sp)
                        Text(p.productCode, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("موجودی:", color = Color(0xFF6B7280), fontSize = 12.sp)
                        Text(p.stock, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("آخرین قیمت:", color = Color(0xFF6B7280), fontSize = 12.sp)
                        Text(p.lastPrice, fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF00695C))
                    }
                }
            }
        }

        // ذخیره و دانلود فایل محصولات
        Surface(
            color = Color.White,
            shape = RoundedCornerShape(12.dp),
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "محصولات ذخیره‌شده: ${savedList.size} قلم",
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { saveProductsDocument(context, savedList) },
                        enabled = savedList.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("دانلود فایل محصولات")
                    }
                    OutlinedButton(
                        onClick = {
                            savedList.clear()
                            activeProduct = null
                        },
                        enabled = savedList.isNotEmpty()
                    ) {
                        Text("پاک کردن")
                    }
                }
            }
        }
    }
}

private fun saveProductsDocument(context: Context, rows: List<ScannedProductItem>) {
    if (rows.isEmpty()) return
    try {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "hamsayeh_products_$stamp.csv"
        val csv = buildString {
            append('\uFEFF')
            append("barcode,product_code,product_name,stock,last_price,scanned_at\n")
            for (r in rows) {
                val cleanName = "\"${r.productName.replace("\"", "\"\"")}\""
                append("${r.barcode},${r.productCode},$cleanName,${r.stock},${r.lastPrice},${r.scannedAt}\n")
            }
        }
        val data = csv.toByteArray(Charsets.UTF_8)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            uri?.let { context.contentResolver.openOutputStream(it)?.use { out -> out.write(data) } }
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            FileOutputStream(File(dir, fileName)).use { it.write(data) }
        }

        Toast.makeText(context, "ذخیره شد در Downloads: $fileName", Toast.LENGTH_LONG).show()
    } catch (e: Exception) {
        Toast.makeText(context, "خطا در ذخیره فایل: ${e.message}", Toast.LENGTH_LONG).show()
    }
}

@Composable
fun ScannerView(onScan: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose { executor.shutdown() }
    }

    AndroidView(
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val barcodeScanner = BarcodeScanning.getClient()
                val analyzer = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1280, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analyzer.setAnalyzer(executor) { proxy ->
                    val media = proxy.image
                    if (media != null) {
                        val img = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                        barcodeScanner.process(img)
                            .addOnSuccessListener { list ->
                                list.firstOrNull()?.rawValue?.let { valStr ->
                                    if (valStr.isNotBlank()) onScan(valStr)
                                }
                            }
                            .addOnCompleteListener { proxy.close() }
                    } else {
                        proxy.close()
                    }
                }

                try {
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analyzer
                    )
                } catch (_: Exception) {
                }
            }, ContextCompat.getMainExecutor(ctx))
            previewView
        },
        modifier = Modifier.fillMaxSize()
    )
}
