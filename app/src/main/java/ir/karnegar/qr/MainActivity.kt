package ir.karnegar.qr

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.Size
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import ir.karnegar.qr.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: ScannerViewModel by viewModels()

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var torchEnabled: Boolean = false
    private var lastHandledPasswordRequestId: Int = 0
    private var lastHandledSaveRequestId: Int = 0
    private var passwordDialog: AlertDialog? = null

    private val requestCameraPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            binding.permissionOverlay.visibility = View.GONE
            startCamera()
        } else {
            showPermissionOverlay()
        }
    }

    private val createDocumentLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        val data = viewModel.pendingBytes
        val fileName = viewModel.uiState.value.pendingFileName
        if (uri == null) {
            viewModel.onSaveCancelled()
            return@registerForActivityResult
        }
        if (data == null) return@registerForActivityResult

        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).use { out ->
                        out.write(data)
                        out.flush()
                    }
                }.isSuccess
            }
            viewModel.onSaveResult(ok, fileName)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            torchEnabled = savedInstanceState.getBoolean(KEY_TORCH, false)
            lastHandledPasswordRequestId = savedInstanceState.getInt(KEY_LAST_PWD_REQ, 0)
            lastHandledSaveRequestId = savedInstanceState.getInt(KEY_LAST_SAVE_REQ, 0)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        setupClicks()
        observeViewModel()
        ensureCameraPermission()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_TORCH, torchEnabled)
        outState.putInt(KEY_LAST_PWD_REQ, lastHandledPasswordRequestId)
        outState.putInt(KEY_LAST_SAVE_REQ, lastHandledSaveRequestId)
    }

    private fun setupClicks() {
        binding.btnReset.setOnClickListener {
            val freshAnalyzer = viewModel.startNewTransfer()
            bindCameraUseCases(freshAnalyzer)
        }

        binding.btnTorch.setOnClickListener {
            val cam = boundCamera ?: return@setOnClickListener
            if (cam.cameraInfo.hasFlashUnit()) {
                torchEnabled = !torchEnabled
                cam.cameraControl.enableTorch(torchEnabled)
                updateTorchButtonUi()
            }
        }

        binding.btnEnterPassword.setOnClickListener {
            viewModel.requestPasswordDialogAgain()
        }

        binding.btnSaveFile.setOnClickListener {
            viewModel.requestSaveDialogAgain()
        }

        binding.btnGrantPermission.setOnClickListener {
            if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
                requestCameraPermission.launch(Manifest.permission.CAMERA)
            } else {
                val intent = Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null)
                )
                startActivity(intent)
            }
        }
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiState.collect { state ->
                    renderState(state)
                }
            }
        }
    }

    private fun renderState(state: ScannerUiState) {
        binding.txtStatus.text = state.statusText
        val statusColorRes = when (state.tone) {
            MessageTone.NORMAL -> R.color.text_primary
            MessageTone.SUCCESS -> R.color.accent_green
            MessageTone.WARNING -> R.color.accent_amber
            MessageTone.ERROR -> R.color.accent_red
        }
        binding.txtStatus.setTextColor(ContextCompat.getColor(this, statusColorRes))

        if (state.total > 0) {
            binding.progressSection.visibility = View.VISIBLE
            binding.progressBar.max = state.total
            binding.progressBar.progress = state.received
            binding.txtProgressCount.text = "${state.received} / ${state.total} (${state.progressPercent}%)"

            if (state.missingFrames.isNotEmpty()) {
                binding.txtMissing.visibility = View.VISIBLE
                val preview = state.missingFrames.take(12).joinToString("، ")
                val suffix = if (state.missingFrames.size > 12) " و ${state.missingFrames.size - 12} مورد دیگر" else ""
                binding.txtMissing.text = "بخش‌های باقی‌مانده: $preview$suffix"
            } else {
                binding.txtMissing.visibility = View.GONE
            }
        } else {
            binding.progressSection.visibility = View.GONE
            binding.txtMissing.visibility = View.GONE
        }

        binding.unlockProgress.visibility = if (state.isUnlocking) View.VISIBLE else View.GONE
        binding.btnEnterPassword.visibility =
            if (state.awaitingPassword && !state.isUnlocking) View.VISIBLE else View.GONE
        binding.btnSaveFile.visibility =
            if (state.hasPendingFile) View.VISIBLE else View.GONE

        if (state.hasPendingFile && state.pendingFileName != null) {
            val kb = state.pendingByteCount / 1024.0
            binding.btnSaveFile.text = String.format(Locale.US, "ذخیره فایل (%.1f KB)", kb)
        }

        if (state.passwordDialogRequestId > lastHandledPasswordRequestId && state.awaitingPassword) {
            lastHandledPasswordRequestId = state.passwordDialogRequestId
            showPasswordDialog()
        }

        if (state.saveDialogRequestId > lastHandledSaveRequestId && state.hasPendingFile) {
            lastHandledSaveRequestId = state.saveDialogRequestId
            val name = state.pendingFileName ?: "Karnegar_Data.json"
            createDocumentLauncher.launch(name)
        }
    }

    private fun showPasswordDialog() {
        passwordDialog?.dismiss()
        val input = EditText(this).apply {
            hint = getString(R.string.password_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
        val container = FrameLayout(this).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }

        passwordDialog = AlertDialog.Builder(this)
            .setTitle(R.string.password_dialog_title)
            .setMessage(R.string.password_dialog_message)
            .setView(container)
            .setPositiveButton(R.string.action_unlock) { _, _ ->
                val chars = input.text.toString().toCharArray()
                input.text.clear()
                viewModel.submitPassword(chars)
            }
            .setNegativeButton(R.string.action_cancel) { _, _ ->
                input.text.clear()
            }
            .create()
        passwordDialog?.show()
    }

    private fun ensureCameraPermission() {
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            binding.permissionOverlay.visibility = View.GONE
            startCamera()
        } else {
            requestCameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun showPermissionOverlay() {
        binding.permissionOverlay.visibility = View.VISIBLE
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            runCatching {
                cameraProvider = providerFuture.get()
                bindCameraUseCases(viewModel.getOrCreateAnalyzer())
            }.onFailure {
                viewModel.onCameraError("خطا در راه‌اندازی دوربین: ${it.localizedMessage ?: "نامشخص"}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun bindCameraUseCases(analyzer: QrAnalyzer) {
        val provider = cameraProvider ?: return
        val preview = Preview.Builder()
            .build()
            .also { it.setSurfaceProvider(binding.previewView.surfaceProvider) }

        val resolutionSelector = ResolutionSelector.Builder()
            .setResolutionStrategy(
                ResolutionStrategy(
                    Size(1920, 1080),
                    ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER
                )
            )
            .build()

        val imageAnalysis = ImageAnalysis.Builder()
            .setResolutionSelector(resolutionSelector)
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .also { it.setAnalyzer(viewModel.worker, analyzer) }

        try {
            provider.unbindAll()
            boundCamera = provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                imageAnalysis
            )
            val hasFlash = boundCamera?.cameraInfo?.hasFlashUnit() == true
            binding.btnTorch.visibility = if (hasFlash) View.VISIBLE else View.GONE
            if (hasFlash) {
                boundCamera?.cameraControl?.enableTorch(torchEnabled)
                updateTorchButtonUi()
            }
        } catch (ex: Exception) {
            viewModel.onCameraError("عدم دسترسی به دوربین پشتی: ${ex.localizedMessage ?: "نامشخص"}")
        }
    }

    private fun updateTorchButtonUi() {
        binding.btnTorch.text = if (torchEnabled) getString(R.string.torch_off) else getString(R.string.torch_on)
    }

    override fun onResume() {
        super.onResume()
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted && binding.permissionOverlay.visibility == View.VISIBLE) {
            binding.permissionOverlay.visibility = View.GONE
            startCamera()
        }
    }

    override fun onDestroy() {
        passwordDialog?.dismiss()
        passwordDialog = null
        super.onDestroy()
    }

    companion object {
        private const val KEY_TORCH = "torch_enabled"
        private const val KEY_LAST_PWD_REQ = "last_pwd_req"
        private const val KEY_LAST_SAVE_REQ = "last_save_req"
    }
}
