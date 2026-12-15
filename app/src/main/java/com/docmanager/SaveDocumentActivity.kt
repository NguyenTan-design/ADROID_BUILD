@file:OptIn(ExperimentalLayoutApi::class)

package com.docmanager

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Mở hộp thoại "Lưu tài liệu". uri = null thì hộp chọn file hiện ra trước. */
fun Context.openSaveDocument(uri: String? = null) {
    val i = Intent(this, SaveDocumentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (uri != null) i.putExtra("uri", uri)
    startActivity(i)
}

class SaveDocumentViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx: Context = app
    private val db = Db.get(app)
    private val prefs = app.getSharedPreferences("state", Context.MODE_PRIVATE)

    var source by mutableStateOf<Uri?>(null); private set
    var fileName by mutableStateOf(""); private set
    var title by mutableStateOf("")
    var type by mutableStateOf<String?>(null)
    var types by mutableStateOf<List<String>>(emptyList()); private set
    var typesMsg by mutableStateOf(""); private set
    var dirName by mutableStateOf<String?>(null); private set
    var saving by mutableStateOf(false); private set
    var done by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var folderRequest by mutableStateOf(false)
    var fileRequested = false
    private var pickingConfig = false
    private var pendingSave = false

    init {
        dirName = nameOf(prefs.getString(DIR_KEY, null))
        loadTypes()
    }

    fun pickSource(uri: Uri) {
        if (source != null) return
        if (uri.scheme != "content") { fail("Không đọc được file này."); return }
        source = uri
        viewModelScope.launch {
            val n = withContext(Dispatchers.IO) { Saf.displayName(ctx, uri) }
                ?: uri.lastPathSegment?.substringAfterLast('/') ?: "document"
            fileName = n
            title = n
        }
    }

    fun fail(msg: String) {
        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
        done = true
    }

    private fun loadTypes() {
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { TypeConfig.load(ctx) }
            types = r.values
            typesMsg = if (r.values.isEmpty()) r.message else ""
            if (type !in r.values) type = null
        }
    }

    fun reloadTypes() {
        if (prefs.getString("config", null) == null) {
            pickingConfig = true
            folderRequest = true
        } else loadTypes()
    }

    fun changeDir() { pendingSave = false; pickingConfig = false; folderRequest = true }

    fun onTreePicked(uri: Uri?) {
        if (uri == null) { pendingSave = false; pickingConfig = false; return }
        try {
            ctx.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        } catch (_: Exception) {
        }
        if (pickingConfig) {
            pickingConfig = false
            prefs.edit().putString("config", uri.toString()).apply()
            loadTypes()
            return
        }
        prefs.edit().putString(DIR_KEY, uri.toString()).apply()
        dirName = nameOf(uri.toString())
        if (pendingSave) { pendingSave = false; save() }
    }

    fun save() {
        val src = source ?: return
        val t = type ?: return
        if (saving) return
        saving = true
        error = null
        viewModelScope.launch {
            try {
                val dir = prefs.getString(DIR_KEY, null)
                // thư mục đã nhớ bị xóa / mất quyền -> hỏi lại
                val usable = dir != null && withContext(Dispatchers.IO) {
                    val d = Uri.parse(dir)
                    Saf.info(ctx, Saf.docUri(d, Saf.rootDocId(d))) != null
                }
                if (!usable) {
                    pendingSave = true
                    pickingConfig = false
                    folderRequest = true
                    return@launch
                }
                val q = saveDocumentFile(ctx, db, dir!!, src, fileName, collapse(title), t)
                Toast.makeText(ctx, "Đã lưu ${q.docNo}", Toast.LENGTH_LONG).show()
                done = true
            } catch (e: Exception) {
                error = "${e.message ?: e.javaClass.simpleName}\nHãy bấm \"Đổi\" để chọn lại thư mục lưu."
            } finally {
                saving = false
            }
        }
    }

    private fun nameOf(s: String?): String? = s?.let {
        try {
            DocumentsContract.getTreeDocumentId(Uri.parse(it)).substringAfterLast('/').substringAfter(':')
                .ifEmpty { "Bộ nhớ trong" }
        } catch (_: Exception) { it }
    }

    private companion object {
        const val DIR_KEY = "qn_file_dir"           // tách riêng với thư mục ảnh OCR (qn_dir)
    }
}

/** Dùng cho: menu trong app, nút Quick Note nổi và "Chia sẻ" từ ứng dụng khác. */
class SaveDocumentActivity : ComponentActivity() {
    private val vm: SaveDocumentViewModel by viewModels()

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val shared: Uri? = if (intent.action == Intent.ACTION_SEND) {
            if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            else intent.getParcelableExtra(Intent.EXTRA_STREAM)
        } else intent.getStringExtra("uri")?.let { Uri.parse(it) }
        if (shared != null) vm.pickSource(shared)
        else if (intent.action == Intent.ACTION_SEND) vm.fail("Ứng dụng gửi không kèm file.")
        setContent { SaveDocumentScreen(vm) { finish() } }
    }
}

@Composable
fun SaveDocumentScreen(vm: SaveDocumentViewModel, onFinish: () -> Unit) {
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.pickSource(uri) else onFinish()
    }
    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { vm.onTreePicked(it) }
    LaunchedEffect(Unit) {
        if (vm.source == null && !vm.done && !vm.fileRequested) {
            vm.fileRequested = true
            filePicker.launch(arrayOf("*/*"))
        }
    }
    LaunchedEffect(vm.folderRequest) {
        if (vm.folderRequest) {
            vm.folderRequest = false
            treePicker.launch(null)
        }
    }
    LaunchedEffect(vm.done) { if (vm.done) onFinish() }

    MaterialTheme(colorScheme = lightColorScheme()) {
        if (vm.source != null && !vm.done) {
            AlertDialog(
                onDismissRequest = { if (!vm.saving) onFinish() },
                properties = DialogProperties(dismissOnClickOutside = false),
                title = { Text("Lưu tài liệu") },
                text = {
                    Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                        Text("📄 ${vm.fileName}", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        Text("Title:", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        OutlinedTextField(vm.title, { vm.title = it }, Modifier.fillMaxWidth(), maxLines = 4)
                        Spacer(Modifier.height(8.dp))
                        Text("Chọn giá trị cột TYPE:", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(4.dp))
                        if (vm.types.isEmpty()) {
                            Text(
                                vm.typesMsg.ifEmpty { "Chưa có danh sách TYPE." } +
                                    "\nHãy đặt file TYPE.config vào thư mục config rồi bấm Reload Config.",
                                color = Color(0xFFC62828), fontSize = 12.sp
                            )
                            TextButton({ vm.reloadTypes() }) { Text("⚙ Reload Config") }
                        } else {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                vm.types.forEach { t -> FilterBtn(t, TYPE_STYLE, vm.type == t) { vm.type = t } }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Tài liệu lưu vào: " + (vm.dirName ?: "(chưa chọn - sẽ hỏi khi bấm Save)"),
                                fontSize = 12.sp, color = Color(0xFF555555), modifier = Modifier.weight(1f)
                            )
                            TextButton({ vm.changeDir() }) { Text("Đổi") }
                        }
                        Text(
                            "Document No = tên file, Category = SPECIAL DOC, ngày = hôm nay (DD/MM/YYYY).",
                            fontSize = 11.sp, color = Color.Gray
                        )
                        vm.error?.let { Text(it, color = Color(0xFFC62828), fontSize = 12.sp) }
                    }
                },
                confirmButton = {
                    TextButton({ vm.save() }, enabled = vm.type != null && !vm.saving) {
                        Text(if (vm.saving) "Đang lưu..." else "Save")
                    }
                },
                dismissButton = { TextButton({ onFinish() }, enabled = !vm.saving) { Text("Cancel") } }
            )
        }
    }
}
