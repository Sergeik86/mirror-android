package com.example.mirror

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme {
                MirrorScreen()
            }
        }
    }
}

@Composable
fun MirrorScreen() {
    val context = LocalContext.current
    val activity = context as? Activity
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCamera by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasCamera = granted }

    if (!hasCamera) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .safeDrawingPadding(),
            contentAlignment = Alignment.Center
        ) {
            Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                Text("Разрешить камеру")
            }
        }
        return
    }

    val prefs = remember {
        context.getSharedPreferences("mirror_prefs", Context.MODE_PRIVATE)
    }
    var showGuide by remember {
        mutableStateOf(!prefs.getBoolean("onboarding_shown", false))
    }

    LaunchedEffect(showGuide) {
        if (showGuide) {
            prefs.edit().putBoolean("onboarding_shown", true).apply()
        }
    }

    var camera by remember { mutableStateOf<Camera?>(null) }
    var useFrontCamera by remember { mutableStateOf(true) }
    var lightOn by remember { mutableStateOf(false) }
    var warmLight by remember { mutableStateOf(false) }
    var zoom by remember { mutableFloatStateOf(0f) }
    var frozen by remember { mutableStateOf<Bitmap?>(null) }
    var showControls by remember { mutableStateOf(false) }
    var interactionTick by remember { mutableIntStateOf(0) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }

    val screenLightOn = lightOn && useFrontCamera
    val torchOn = lightOn && !useFrontCamera
    val hasFlash = camera?.cameraInfo?.hasFlashUnit() == true
    val dismissThresholdPx = with(LocalDensity.current) { 72.dp.toPx() }

    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }

    LaunchedEffect(previewView, lifecycleOwner, useFrontCamera) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = previewView.surfaceProvider
            }
            val selector = if (useFrontCamera) {
                CameraSelector.DEFAULT_FRONT_CAMERA
            } else {
                CameraSelector.DEFAULT_BACK_CAMERA
            }
            provider.unbindAll()
            camera = provider.bindToLifecycle(
                lifecycleOwner,
                selector,
                preview
            )
            camera?.cameraControl?.setLinearZoom(zoom * 0.5f)
        }, ContextCompat.getMainExecutor(context))
    }

    LaunchedEffect(camera, zoom) {
        camera?.cameraControl?.setLinearZoom(zoom * 0.5f)
    }

    LaunchedEffect(camera, torchOn) {
        val cam = camera ?: return@LaunchedEffect
        if (cam.cameraInfo.hasFlashUnit()) {
            cam.cameraControl.enableTorch(torchOn)
        }
    }

    LaunchedEffect(showControls, interactionTick, showGuide) {
        if (showControls && !showGuide) {
            delay(5000L)
            showControls = false
        }
    }

    LaunchedEffect(showControls) {
        if (!showControls) dragOffsetY = 0f
    }

    DisposableEffect(activity, lifecycleOwner, screenLightOn) {
        fun applyBrightness(value: Float) {
            val win = activity?.window ?: return
            win.attributes = win.attributes.apply { screenBrightness = value }
        }

        applyBrightness(if (screenLightOn) 1f else -1f)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) applyBrightness(-1f)
            if (event == Lifecycle.Event.ON_RESUME && screenLightOn) applyBrightness(1f)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            applyBrightness(-1f)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTransformGestures { _, _, gestureZoom, _ ->
                    if (abs(gestureZoom - 1f) > 0.005f) {
                        zoom = (zoom + (gestureZoom - 1f) * 0.8f).coerceIn(0f, 1f)
                        if (showControls) interactionTick++
                    }
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                showControls = !showControls
                if (showControls) interactionTick++
            }
    ) {
        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())

        frozen?.let { bmp ->
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (screenLightOn) {
            val borderColor = if (warmLight) Color(0xFFFFE4B5) else Color.White
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .border(22.dp, borderColor)
            )
        }

        AnimatedVisibility(
            visible = showControls,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .safeDrawingPadding()
                .padding(16.dp)
        ) {
            Column(
                modifier = Modifier
                    .offset { IntOffset(0, dragOffsetY.roundToInt()) }
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.5f), MaterialTheme.shapes.large)
                    .draggable(
                        orientation = Orientation.Vertical,
                        state = rememberDraggableState { delta ->
                            dragOffsetY = (dragOffsetY + delta).coerceAtLeast(0f)
                            interactionTick++
                        },
                        onDragStopped = {
                            if (dragOffsetY > dismissThresholdPx) {
                                showControls = false
                            } else {
                                dragOffsetY = 0f
                            }
                        }
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { interactionTick++ }
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .width(36.dp)
                        .height(4.dp)
                        .background(Color.White.copy(alpha = 0.5f), MaterialTheme.shapes.small)
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Slider(
                        value = zoom,
                        onValueChange = {
                            zoom = it
                            interactionTick++
                        },
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        onClick = {
                            showGuide = true
                            interactionTick++
                        },
                        modifier = Modifier.size(40.dp),
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text("?", color = Color.White, maxLines = 1)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            lightOn = !lightOn
                            interactionTick++
                        },
                        enabled = useFrontCamera || hasFlash,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                    ) {
                        Text(if (lightOn) "Свет: вкл" else "Свет", maxLines = 1)
                    }
                    Button(
                        onClick = {
                            warmLight = !warmLight
                            interactionTick++
                        },
                        enabled = screenLightOn,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                    ) {
                        Text(if (warmLight) "Тёплый" else "Белый", maxLines = 1)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            frozen = if (frozen == null) previewView.bitmap else null
                            interactionTick++
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                    ) {
                        Text(if (frozen == null) "Пауза" else "Живое", maxLines = 1)
                    }
                    Button(
                        onClick = {
                            frozen = null
                            lightOn = false
                            useFrontCamera = !useFrontCamera
                            interactionTick++
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                    ) {
                        Text(if (useFrontCamera) "Тыловая" else "Фронт", maxLines = 1)
                    }
                }
            }
        }

        if (showGuide) {
            AlertDialog(
                onDismissRequest = {
                    showGuide = false
                    interactionTick++
                },
                title = { Text("Как пользоваться") },
                text = {
                    Text(
                        "• Тап — панель (прячется за 5 сек или свайпом вниз)\n" +
                        "• Два пальца / ползунок — зум\n" +
                        "• Свет — рамка + яркость (на тыловой — вспышка)\n" +
                        "• Белый / Тёплый — тон рамки\n" +
                        "• Пауза / Живое — стоп-кадр\n" +
                        "• Тыловая / Фронт — смена камеры"
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showGuide = false
                            interactionTick++
                        }
                    ) {
                        Text("Понятно")
                    }
                }
            )
        }
    }
}
