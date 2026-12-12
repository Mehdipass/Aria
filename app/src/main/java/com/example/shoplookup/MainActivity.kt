package com.example.shoplookup

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.util.Size
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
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
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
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
import java.util.concurrent.TimeUnit

data class ScannedProductItem(
    val barcode: String,
    val proCode: String,
    val proDes: String,
    val model: String,
    val qty: String,
    val labelPrice: String,
    val salePrice: String,
    val scannedAt: String
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                MainShopScreen()
            }
        }
    }
}

private fun sanitizeIp(input: String): String =
    input.trim()
        .removePrefix("http://")
        .removePrefix("https://")
        .substringBefore("/")
        .substringBefore(":")
        .trim()

private fun triggerBeepAndVibrate(context: Context) {
    try {
        val toneGen = ToneGenerator(AudioManager.STREAM_MUSIC, 95)
        toneGen.startTone(ToneGenerator.TONE_PROP_BEEP, 90)
    } catch (_: Exception) {
    }

    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator?.vibrate(
                VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE)
            )
        } else {
            @Suppress("DEPRECATION")
            val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(45, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(45)
            }
        }
    } catch (_: Exception) {
    }
}

@Composable
fun MainShopScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("hamsayeh_prefs", Context.MODE_PRIVATE) }

    var ipText by remember { mutableStateOf(prefs.getString("ip", "172.18.3.205") ?: "172.18.3.205") }
    var testResult by remember { mutableStateOf("وضعیت اتصال: بررسی نشده") }
    var testOk by remember { mutableStateOf<Boolean?>(null) }
    var testing by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }

    var camGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        )
    }
    val askCam = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        camGranted = it
    }
    LaunchedEffect(Unit) {
        if (!camGranted) askCam.launch(Manifest.permission.CAMERA)
    }

    var latestItem by remember { mutableStateOf<ScannedProductItem?>(null) }
    var errText by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var prevCode by remember { mutableStateOf("") }
    var prevTime by remember { mutableLongStateOf(0L) }
    val collectedItems = remember { mutableStateListOf<ScannedProductItem>() }

    fun checkConnection() {
        val ip = sanitizeIp(ipText)
        if (ip.isEmpty()) {
            testOk = false
            testResult = "وضعیت اتصال: آدرس IP خالی است"
            return
        }
        ipText = ip
        prefs.edit().putString("ip", ip).apply()
        scope.launch {
            testing = true
            testOk = null
            testResult = "وضعیت اتصال: در حال تست $ip:8000 ..."
            val ok = withContext(Dispatchers.IO) {
                try {
                    val conn = (URL("http://$ip:8000/lookup?barcode=ping").openConnection() as HttpURLConnection).apply {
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
            testing = false
            testOk = ok
            testResult = if (ok) "وضعیت اتصال: متصل به $ip" else "وضعیت اتصال: ناموفق ($ip)"
        }
    }

    fun queryBarcode(rawBarcode: String) {
        val ip = sanitizeIp(ipText)
        if (ip.isEmpty()) {
            errText = "ابتدا IP سرور را وارد کنید."
            return
        }
        scope.launch {
            loading = true
            errText = null
            try {
                val q = URLEncoder.encode(rawBarcode.trim(), "UTF-8")
                val (code, body) = withContext(Dispatchers.IO) {
                    val conn = (URL("http://$ip:8000/lookup?barcode=$q").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 4000
                        readTimeout = 4000
                    }
                    val status = conn.responseCode
                    val text = (if (status in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() } ?: ""
                    conn.disconnect()
                    status to text
                }
                if (code == 200) {
                    val j = JSONObject(body)
                    val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
                    val sale = j.optString("sale_price", j.optString("last_price", "0"))
                    val label = j.optString("label_price", sale)
                    val item = ScannedProductItem(
                        barcode = j.optString("barcode", rawBarcode),
                        proCode = j.optString("product_code", "-"),
                        proDes = j.optString("product_name", "-"),
                        model = j.optString("model", "-"),
                        qty = j.optString("stock", "0"),
                        labelPrice = label,
                        salePrice = sale,
                        scannedAt = nowStr
                    )
                    latestItem = item
                    val idx = collectedItems.indexOfFirst { it.barcode == item.barcode }
                    if (idx >= 0) collectedItems[idx] = item else collectedItems.add(0, item)
                } else {
                    errText = try {
                        JSONObject(body).optString("detail", "کالا یافت نشد.")
                    } catch (_: Exception) {
                        "خطای سرور: $code"
                    }
                }
            } catch (_: Exception) {
                errText = "ارتباط با سرور $ip برقرار نشد."
            } finally {
                loading = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFE5E7EB))
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Image(
                    painter = painterResource(id = R.drawable.logo_hamsayeh),
                    contentDescription = "همسایه آریا",
                    modifier = Modifier.size(36.dp)
                )
                Text(
                    text = "همسایه آریا",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
                Image(
                    painter = painterResource(id = R.drawable.logo_shirin_asal),
                    contentDescription = "شیرین عسل",
                    modifier = Modifier.size(36.dp)
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = ipText,
                    onValueChange = { ipText = it },
                    label = { Text("IP سرور") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            val clean = sanitizeIp(ipText)
                            ipText = clean
                            prefs.edit().putString("ip", clean).apply()
                            Toast.makeText(context, "IP ذخیره شد", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("ذخیره IP")
                    }
                    Button(
                        onClick = { checkConnection() },
                        enabled = !testing,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF047857)),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (testing) "در حال تست..." else "تست اتصال")
                    }
                }
                Text(
                    text = testResult,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = when (testOk) {
                        true -> Color(0xFF047857)
                        false -> Color(0xFFB91C1C)
                        null -> Color(0xFF374151)
                    }
                )
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("اسکنر بارکد (فوکوس خودکار)", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    TextButton(
                        onClick = { torchEnabled = !torchEnabled },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                    ) {
                        Text(
                            text = if (torchEnabled) "فلش: روشن" else "فلش: خاموش",
                            fontSize = 12.sp,
                            color = if (torchEnabled) Color(0xFFD97706) else Color(0xFF1D4ED8)
                        )
                    }
                }

                if (camGranted) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.75f)
                            .height(115.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .border(2.dp, Color(0xFF1D4ED8), RoundedCornerShape(10.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        FastCameraBarcodeBox(
                            torchOn = torchEnabled,
                            onCode = { code ->
                                val now = System.currentTimeMillis()
                                val isNewCode = code != prevCode
                                if (isNewCode || now - prevTime > 1200L) {
                                    prevCode = code
                                    prevTime = now
                                    triggerBeepAndVibrate(context)
                                    queryBarcode(code)
                                }
                            }
                        )
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(0.88f)
                                .height(2.dp)
                                .background(Color(0xCCEF4444))
                        )
                    }
                } else {
                    Button(onClick = { askCam.launch(Manifest.permission.CAMERA) }) {
                        Text("مجوز دوربین")
                    }
                }
            }
        }

        if (loading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        errText?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFEE2E2)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(err, color = Color(0xFF991B1B), fontSize = 12.sp, modifier = Modifier.padding(10.dp))
            }
        }

        latestItem?.let { p ->
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(p.proDes, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text("کد محصول: ${p.proCode}", fontSize = 12.sp)
                    Text("مدل: ${p.model}", fontSize = 12.sp)
                    Text("بارکد: ${p.barcode}", fontSize = 12.sp)
                    Text("تعداد (موجودی): ${p.qty}", fontSize = 12.sp)
                    Text("قیمت پایه: ${p.labelPrice}", fontSize = 12.sp, color = Color(0xFF374151))
                    Text("قیمت فروش: ${p.salePrice}", fontWeight = FontWeight.Bold, fontSize = 14.sp, color = Color(0xFF047857))
                }
            }
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = Color.White),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("تعداد محصولات ثبت‌شده: ${collectedItems.size}", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { saveCollectedCsv(context, collectedItems) },
                        enabled = collectedItems.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("دانلود فایل محصولات")
                    }
                    OutlinedButton(
                        onClick = {
                            collectedItems.clear()
                            latestItem = null
                        },
                        enabled = collectedItems.isNotEmpty()
                    ) {
                        Text("پاک کردن")
                    }
                }
            }
        }
    }
}

private fun saveCollectedCsv(context: Context, items: List<ScannedProductItem>) {
    if (items.isEmpty()) return
    try {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(Date())
        val fileName = "products_export_$stamp.csv"
        val content = buildString {
            append('\uFEFF')
            append("barcode,pro_code,pro_des,model,qty,label_price,sale_price,scanned_at\n")
            for (item in items) {
                val escDes = "\"${item.proDes.replace("\"", "\"\"")}\""
                val escModel = "\"${item.model.replace("\"", "\"\"")}\""
                append("${item.barcode},${item.proCode},$escDes,$escModel,${item.qty},${item.labelPrice},${item.salePrice},${item.scannedAt}\n")
            }
        }.toByteArray(Charsets.UTF_8)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            uri?.let { context.contentResolver.openOutputStream(it)?.use { out -> out.write(content) } }
        } else {
            val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (!dir.exists()) dir.mkdirs()
            FileOutputStream(File(dir, fileName)).use { it.write(content) }
        }
        Toast.makeText(context, "فایل $fileName در Downloads ذخیره شد.", Toast.LENGTH_LONG).show()
    } catch (e: Exception) {
        Toast.makeText(context, "خطا در ذخیره فایل: ${e.message}", Toast.LENGTH_LONG).show()
    }
}

@Composable
fun FastCameraBarcodeBox(
    torchOn: Boolean,
    onCode: (String) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }

    LaunchedEffect(torchOn, boundCamera) {
        try {
            if (boundCamera?.cameraInfo?.hasFlashUnit() == true) {
                boundCamera?.cameraControl?.enableTorch(torchOn)
            }
        } catch (_: Exception) {
        }
    }

    DisposableEffect(Unit) {
        onDispose { executor.shutdown() }
    }

    AndroidView(
        factory = { ctx ->
            val previewView = PreviewView(ctx).apply {
                implementationMode = PreviewView.ImplementationMode.PERFORMANCE
            }
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener({
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val options = BarcodeScannerOptions.Builder()
                    .setBarcodeFormats(
                        Barcode.FORMAT_EAN_13,
                        Barcode.FORMAT_EAN_8,
                        Barcode.FORMAT_UPC_A,
                        Barcode.FORMAT_UPC_E,
                        Barcode.FORMAT_CODE_128,
                        Barcode.FORMAT_CODE_39,
                        Barcode.FORMAT_ITF
                    )
                    .build()
                val scanner = BarcodeScanning.getClient(options)

                val analyzer = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1920, 1080))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analyzer.setAnalyzer(executor) { proxy ->
                    val media = proxy.image
                    if (media != null) {
                        val img = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                        scanner.process(img)
                            .addOnSuccessListener { barcodes ->
                                barcodes.firstOrNull()?.rawValue?.let { raw ->
                                    if (raw.isNotBlank()) onCode(raw)
                                }
                            }
                            .addOnCompleteListener { proxy.close() }
                    } else {
                        proxy.close()
                    }
                }

                try {
                    provider.unbindAll()
                    val cam = provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analyzer
                    )
                    boundCamera = cam

                    previewView.post {
                        val factory = previewView.meteringPointFactory
                        val centerPoint = factory.createPoint(
                            previewView.width / 2f,
                            previewView.height / 2f
                        )
                        val action = FocusMeteringAction.Builder(centerPoint)
                            .setAutoCancelDuration(2, TimeUnit.SECONDS)
                            .build()
                        cam.cameraControl.startFocusAndMetering(action)
                    }

                    previewView.setOnTouchListener { _, event ->
                        if (event.action == MotionEvent.ACTION_DOWN) {
                            val point = previewView.meteringPointFactory.createPoint(event.x, event.y)
                            val action = FocusMeteringAction.Builder(point).build()
                            cam.cameraControl.startFocusAndMetering(action)
                        }
                        true
                    }
                } catch (_: Exception) {
                }
            }, ContextCompat.getMainExecutor(ctx))
            previewView
        },
        modifier = Modifier.fillMaxSize()
    )
}
