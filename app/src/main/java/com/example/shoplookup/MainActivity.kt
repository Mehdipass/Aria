package com.example.shoplookup

import android.Manifest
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

    var serverUrl by remember { mutableStateOf("http://192.168.1.50:8000") }
    var isScanning by remember { mutableStateOf(true) }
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
    }

    fun queryBarcode(scanned: String) {
        if (scanned.isBlank() || isLoading) return
        lastScannedCode = scanned
        isScanning = false
        isLoading = true
        errorMessage = null

        scope.launch {
            val result = ProductLookupClient.fetchProduct(serverUrl, scanned)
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

        OutlinedTextField(
            value = serverUrl,
            onValueChange = { serverUrl = it },
            label = { Text("آدرس سرور داخلی (Wi-Fi)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .clip(RoundedCornerShape(10.dp))
        ) {
            if (hasCameraPermission && isScanning) {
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
                                } else {
                                    errorMessage = null
                                    isScanning = true
                                }
                            }
                        ) {
                            Text(if (!hasCameraPermission) "اجازه دسترسی به دوربین" else "اسکن بارکد جدید")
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
                    errorMessage = null
                    isScanning = true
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
