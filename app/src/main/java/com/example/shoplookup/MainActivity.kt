package com.example.shoplookup

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

private val BrandPrimary = Color(0xFFD32F2F)
private val BrandAccent = Color(0xFFF3921F)

private const val PREFS_NAME = "shop_lookup_prefs"
private const val KEY_SERVER_URL = "server_url"

private fun normalizeServerUrl(rawInput: String): String {
    var value = rawInput.trim().trimEnd('/')
    if (value.isEmpty()) return ""
    if (!value.startsWith("http://", ignoreCase = true) &&
        !value.startsWith("https://", ignoreCase = true)
    ) {
        value = "http://$value"
    }
    val withoutScheme = value.removePrefix("http://").removePrefix("https://")
    val hasPort = withoutScheme.substringAfter("/", "").contains(":") ||
        (!withoutScheme.contains("/") && withoutScheme.contains(":"))
    if (!hasPort) {
        value = "$value:8000"
    }
    return value
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(
                    colorScheme = lightColorScheme(
                        primary = BrandPrimary,
                        secondary = BrandAccent
                    )
                ) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        ShopBarcodeScreen()
                    }
                }
            }
        }
    }
}

@Composable
fun ShopBarcodeScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    val savedUrl = remember { prefs.getString(KEY_SERVER_URL, "") ?: "" }
    var serverUrlInput by remember { mutableStateOf(savedUrl) }
    var activeServerUrl by remember { mutableStateOf(normalizeServerUrl(savedUrl)) }
    var saveFeedback by remember { mutableStateOf<String?>(null) }

    var isScanning by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var product by remember { mutableStateOf<ProductInfo?>(null) }
    var lastScannedCode by remember { mutableStateOf("") }

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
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
        if (activeServerUrl.isNotBlank() && hasCameraPermission) {
            isScanning = true
        }
    }

    fun saveServerAddress(): Boolean {
        val normalized = normalizeServerUrl(serverUrlInput)
        if (normalized.isBlank()) {
            errorMessage = "لطفاً ابتدا آدرس IP سرور فروشگاه را وارد کنید."
            saveFeedback = null
            return false
        }
        prefs.edit().putString(KEY_SERVER_URL, normalized).apply()
        serverUrlInput = normalized
        activeServerUrl = normalized
        errorMessage = null
        saveFeedback = "آدرس ذخیره شد: $normalized"
        return true
    }

    fun queryBarcode(scanned: String) {
        if (scanned.isBlank() || isLoading) return
        val targetUrl = normalizeServerUrl(serverUrlInput).ifBlank { activeServerUrl }
        if (targetUrl.isBlank()) {
            isScanning = false
            errorMessage = "آدرس سرور فروشگاه وارد نشده است. آدرس را وارد و ذخیره کنید."
            return
        }
        activeServerUrl = targetUrl
        lastScannedCode = scanned
        isScanning = false
        isLoading = true
        errorMessage = null

        scope.launch {
            val result = ProductLookupClient.fetchProduct(targetUrl, scanned)
            isLoading = false
            result
                .onSuccess { info ->
                    product = info
                    errorMessage = null
                }
                .onFailure { err ->
                    product = null
                    errorMessage = err.message
                }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        BrandHeader()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = serverUrlInput,
                onValueChange = {
                    serverUrlInput = it
                    saveFeedback = null
                },
                label = { Text("آدرس سرور فروشگاه (مثال: 192.168.1.50)") },
                placeholder = { Text("http://192.168.1.50:8000") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.weight(1f)
            )

            Button(
                onClick = {
                    if (saveServerAddress() && hasCameraPermission) {
                        isScanning = true
                    }
                }
            ) {
                Text("ذخیره")
            }
        }

        saveFeedback?.let { msg ->
            Text(
                text = msg,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(200.dp)
                .clip(RoundedCornerShape(10.dp))
        ) {
            if (hasCameraPermission && isScanning && normalizeServerUrl(serverUrlInput).isNotBlank()) {
                BarcodeCameraPreview(
                    onBarcodeDetected = { code -> queryBarcode(code) }
                )
            } else {
                Card(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Button(
                            onClick = {
                                if (!hasCameraPermission) {
                                    permissionLauncher.launch(Manifest.permission.CAMERA)
                                } else if (saveServerAddress()) {
                                    errorMessage = null
                                    isScanning = true
                                }
                            }
                        ) {
                            Text(
                                when {
                                    !hasCameraPermission -> "اجازه دسترسی به دوربین"
                                    normalizeServerUrl(serverUrlInput).isBlank() -> "ثبت IP و شروع اسکن"
                                    else -> "اسکن بارکد جدید"
                                }
                            )
                        }
                    }
                }
            }
        }

        if (isLoading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        errorMessage?.let { msg ->
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = msg,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        product?.let { item ->
            Card(
                elevation = CardDefaults.cardElevation(defaultElevation = 3.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InfoRow(title = "بارکد", value = item.barcode)
                    InfoRow(title = "کد محصول", value = item.productCode)
                    InfoRow(title = "نام محصول", value = item.productName)
                    InfoRow(title = "موجودی سیستمی", value = item.stock)
                    InfoRow(title = "آخرین قیمت", value = item.lastPrice)
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    if (saveServerAddress() && hasCameraPermission) {
                        errorMessage = null
                        isScanning = true
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Text("اسکن مجدد")
            }

            if (lastScannedCode.isNotBlank()) {
                OutlinedButton(
                    onClick = { queryBarcode(lastScannedCode) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("استعلام مجدد")
                }
            }
        }
    }
}

@Composable
private fun BrandHeader() {
    Card(
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Image(
                    painter = painterResource(id = R.drawable.logo_hamsayeh),
                    contentDescription = "لوگوی همسایه آریا",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(44.dp)
                )
                Column {
                    Text(
                        text = "همسایه آریا",
                        fontWeight = FontWeight.Bold,
                        color = BrandAccent
                    )
                    Text(
                        text = "استعلام قیمت و موجودی",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Image(
                painter = painterResource(id = R.drawable.logo_shirin_asal),
                contentDescription = "لوگوی شیرین عسل",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .height(38.dp)
                    .widthIn(min = 72.dp, max = 110.dp)
            )
        }
    }
}

@Composable
private fun InfoRow(title: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = "$title:", fontWeight = FontWeight.Bold)
        Text(text = value)
    }
}

@Composable
private fun BarcodeCameraPreview(onBarcodeDetected: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scanner = remember { BarcodeScanning.getClient() }
    val executor = remember { Executors.newSingleThreadExecutor() }
    var alreadyHandled by remember { mutableStateOf(false) }

    AndroidView(
        factory = { ctx ->
            val previewView = androidx.camera.view.PreviewView(ctx)
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)

            cameraProviderFuture.addListener({
                val cameraProvider = cameraProviderFuture.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }

                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(1280, 720))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(executor) { imageProxy ->
                    if (!alreadyHandled) {
                        processImageProxy(scanner, imageProxy) { rawValue ->
                            if (!alreadyHandled) {
                                alreadyHandled = true
                                context.mainExecutor.execute {
                                    onBarcodeDetected(rawValue)
                                }
                            }
                        }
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

@OptIn(ExperimentalGetImage::class)
private fun processImageProxy(
    scanner: com.google.mlkit.vision.barcode.BarcodeScanner,
    imageProxy: ImageProxy,
    onResult: (String) -> Unit
) {
    val mediaImage = imageProxy.image
    if (mediaImage == null) {
        imageProxy.close()
        return
    }

    val image = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
    scanner.process(image)
        .addOnSuccessListener { barcodes ->
            val firstCode = barcodes.firstOrNull()?.rawValue
            if (!firstCode.isNullOrBlank()) {
                onResult(firstCode)
            }
        }
        .addOnCompleteListener {
            imageProxy.close()
        }
}
