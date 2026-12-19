package ir.karnegar.qr

import androidx.lifecycle.ViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

enum class MessageTone {
    NORMAL,
    SUCCESS,
    WARNING,
    ERROR
}

data class ScannerUiState(
    val received: Int = 0,
    val total: Int = 0,
    val missingFrames: List<Int> = emptyList(),
    val statusText: String = "دوربین را به سمت کد QR کارنگار بگیرید",
    val tone: MessageTone = MessageTone.NORMAL,
    val awaitingPassword: Boolean = false,
    val passwordDialogRequestId: Int = 0,
    val isUnlocking: Boolean = false,
    val hasPendingFile: Boolean = false,
    val pendingFileName: String? = null,
    val pendingByteCount: Int = 0,
    val saveDialogRequestId: Int = 0,
    val savedFileName: String? = null,
    val sessionGeneration: Int = 1
) {
    val progressPercent: Int
        get() = if (total > 0) ((received * 100) / total).coerceIn(0, 100) else 0
}

class ScannerViewModel : ViewModel() {

    val worker: ExecutorService = Executors.newSingleThreadExecutor()

    private val _uiState = MutableStateFlow(ScannerUiState())
    val uiState: StateFlow<ScannerUiState> = _uiState.asStateFlow()

    @Volatile
    private var currentAnalyzer: QrAnalyzer? = null

    @Volatile
    var pendingBytes: ByteArray? = null
        private set

    init {
        createFreshAnalyzer()
    }

    fun getOrCreateAnalyzer(): QrAnalyzer {
        return currentAnalyzer ?: createFreshAnalyzer()
    }

    fun startNewTransfer(): QrAnalyzer {
        pendingBytes = null
        val analyzer = createFreshAnalyzer()
        _uiState.update { prev ->
            ScannerUiState(
                statusText = "آماده اسکن انتقال جدید",
                tone = MessageTone.NORMAL,
                sessionGeneration = prev.sessionGeneration + 1
            )
        }
        return analyzer
    }

    private fun createFreshAnalyzer(): QrAnalyzer {
        currentAnalyzer?.close()
        lateinit var created: QrAnalyzer
        created = QrAnalyzer(
            progress = { count, total, left ->
                val done = total > 0 && count == total
                _uiState.update {
                    it.copy(
                        received = count,
                        total = total,
                        missingFrames = left.toList(),
                        statusText = if (done) {
                            "همه بخش‌ها دریافت شد ($count از $total). در حال پردازش..."
                        } else {
                            "در حال دریافت: $count از $total بخش"
                        },
                        tone = if (done) MessageTone.SUCCESS else MessageTone.NORMAL,
                        savedFileName = null
                    )
                }
            },
            ready = { data ->
                pendingBytes = data
                val name = runCatching { created.fileName() }.getOrDefault("Karnegar_Data.json")
                _uiState.update {
                    it.copy(
                        awaitingPassword = false,
                        isUnlocking = false,
                        hasPendingFile = true,
                        pendingFileName = name,
                        pendingByteCount = data.size,
                        saveDialogRequestId = it.saveDialogRequestId + 1,
                        statusText = "فایل آماده ذخیره است ($name)",
                        tone = MessageTone.SUCCESS
                    )
                }
            },
            error = { msg ->
                _uiState.update {
                    it.copy(
                        isUnlocking = false,
                        statusText = msg,
                        tone = MessageTone.ERROR
                    )
                }
            },
            askPassword = {
                _uiState.update {
                    it.copy(
                        awaitingPassword = true,
                        isUnlocking = false,
                        passwordDialogRequestId = it.passwordDialogRequestId + 1,
                        statusText = "فایل پشتیبان رمزگذاری شده است. رمز را وارد کنید.",
                        tone = MessageTone.WARNING
                    )
                }
            }
        )
        currentAnalyzer = created
        return created
    }

    fun submitPassword(password: CharArray) {
        val analyzer = currentAnalyzer
        if (analyzer == null) {
            password.fill('\u0000')
            return
        }
        _uiState.update {
            it.copy(
                isUnlocking = true,
                statusText = "در حال بررسی رمز و رمزگشایی (ممکن است چند ثانیه طول بکشد)...",
                tone = MessageTone.NORMAL
            )
        }
        worker.execute {
            analyzer.unlock(password)
        }
    }

    fun requestPasswordDialogAgain() {
        if (!_uiState.value.awaitingPassword) return
        _uiState.update {
            it.copy(passwordDialogRequestId = it.passwordDialogRequestId + 1)
        }
    }

    fun requestSaveDialogAgain() {
        if (pendingBytes == null) return
        _uiState.update {
            it.copy(saveDialogRequestId = it.saveDialogRequestId + 1)
        }
    }

    fun onSaveResult(success: Boolean, savedName: String?) {
        if (success) {
            pendingBytes = null
            _uiState.update {
                it.copy(
                    hasPendingFile = false,
                    savedFileName = savedName ?: it.pendingFileName,
                    statusText = "فایل با موفقیت ذخیره شد (${savedName ?: it.pendingFileName ?: "JSON"})",
                    tone = MessageTone.SUCCESS
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    statusText = "خطا در ذخیره فایل. می‌توانید دوباره تلاش کنید.",
                    tone = MessageTone.ERROR
                )
            }
        }
    }

    fun onSaveCancelled() {
        if (pendingBytes != null) {
            _uiState.update {
                it.copy(
                    statusText = "ذخیره لغو شد. برای ذخیره مجدد روی دکمه «ذخیره فایل» بزنید.",
                    tone = MessageTone.WARNING
                )
            }
        }
    }

    fun onCameraError(message: String) {
        _uiState.update {
            it.copy(
                statusText = message,
                tone = MessageTone.ERROR
            )
        }
    }

    override fun onCleared() {
        currentAnalyzer?.close()
        currentAnalyzer = null
        pendingBytes = null
        worker.shutdown()
        super.onCleared()
    }
}
