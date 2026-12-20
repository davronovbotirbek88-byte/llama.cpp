
package com.example.llama

import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.text.InputType
import android.graphics.Color
import android.app.AlertDialog
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import android.widget.Button
import androidx.activity.addCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.arm.aichat.AiChat
import com.arm.aichat.InferenceEngine
import com.arm.aichat.gguf.GgufMetadata
import com.arm.aichat.gguf.GgufMetadataReader
import com.google.android.material.floatingactionbutton.FloatingActionButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var ggufTv: TextView
    private lateinit var messagesRv: RecyclerView
    private lateinit var userInputEt: EditText
    private lateinit var userActionFab: FloatingActionButton

    private lateinit var openFileButton: Button
    private lateinit var saveFileButton: Button

    private lateinit var engine: InferenceEngine

    private var generationJob: Job? = null
    private var isModelReady = false

    private var currentDocumentText = ""
    private var currentDocumentName = "edited_document.txt"

    private val messages = mutableListOf<Message>()
    private val lastAssistantMsg = StringBuilder()
    private val messageAdapter = MessageAdapter(messages)

    private val preferences by lazy {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        onBackPressedDispatcher.addCallback {
            Log.w(TAG, "Back pressed")
        }

        ggufTv = findViewById(R.id.gguf)
        messagesRv = findViewById(R.id.messages)
        userInputEt = findViewById(R.id.user_input)
        userActionFab = findViewById(R.id.fab)

        openFileButton = findViewById(R.id.open_file)
        saveFileButton = findViewById(R.id.save_file)

        restoreMessages()

        messagesRv.layoutManager =
            LinearLayoutManager(this).apply {
                stackFromEnd = true
            }

        messagesRv.adapter = messageAdapter

        userInputEt.isEnabled = false
        userActionFab.isEnabled = false

        initializeEngineAndLoadModel()

        userActionFab.setOnClickListener {
            if (isModelReady) {
                handleUserInput()
            } else {
                getContent.launch(arrayOf("*/*"))
            }
        }

        openFileButton.setOnClickListener {
            openTextFile.launch(
                arrayOf("text/plain", "text/*")
            )
        }

        saveFileButton.setOnClickListener {
            if (currentDocumentText.isEmpty()) {
                Toast.makeText(
                    this,
                    "Avval TXT faylni oching!",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                showTextEditor()
            }
        }
    }

    // =========================
    // MODEL INITIALIZATION
    // =========================

    private fun initializeEngineAndLoadModel() {

        lifecycleScope.launch(Dispatchers.IO) {

            try {
                engine =
                    AiChat.getInferenceEngine(applicationContext)

                val savedPath = preferences.getString(
                    KEY_MODEL_PATH,
                    null
                )

                var modelFile = savedPath?.let { path ->
                    File(path).takeIf {
                        it.exists() && it.isFile
                    }
                }

                if (modelFile == null) {

                    val existingModels =
                        ensureModelsDirectory()
                            .listFiles()
                            ?.filter {
                                it.isFile &&
                                it.extension.equals(
                                    "gguf",
                                    ignoreCase = true
                                )
                            }
                            ?: emptyList()

                    if (existingModels.size == 1) {
                        modelFile = existingModels.first()

                        preferences.edit()
                            .putString(
                                KEY_MODEL_PATH,
                                modelFile.absolutePath
                            )
                            .apply()
                    }
                }

                if (modelFile != null) {

                    val selectedFile = modelFile

                    withContext(Dispatchers.Main) {
                        userInputEt.hint =
                            "Model yuklanmoqda..."

                        ggufTv.text =
                            "Saved model loading..."
                    }

                    engine.loadModel(
                        selectedFile.absolutePath
                    )

                    withContext(Dispatchers.Main) {
                        setModelReady(selectedFile)

                        Toast.makeText(
                            this@MainActivity,
                            "Model avtomatik yuklandi!",
                            Toast.LENGTH_SHORT
                        ).show()
                    }

                } else {

                    withContext(Dispatchers.Main) {
                        showModelSelection()
                    }
                }

            } catch (e: CancellationException) {
                throw e

            } catch (e: Exception) {

                Log.e(TAG, "Engine initialization failed", e)

                withContext(Dispatchers.Main) {
                    showModelSelection()

                    Toast.makeText(
                        this@MainActivity,
                        "Model xatosi: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun setModelReady(modelFile: File) {

        isModelReady = true

        ggufTv.text = "Loaded model: ${modelFile.name}"

        userInputEt.hint = "Xabar yozing..."
        userInputEt.isEnabled = true

        userActionFab.setImageResource(
            R.drawable.outline_send_24
        )

        userActionFab.isEnabled = true
    }

    private fun showModelSelection() {

        isModelReady = false

        userInputEt.isEnabled = false
        userInputEt.hint = "Avval GGUF modelni tanlang"

        userActionFab.setImageResource(
            R.drawable.outline_folder_open_24
        )

        userActionFab.isEnabled = true
    }

    // =========================
    // MODEL FILE PICKER
    // =========================

    private val getContent =
        registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->

            Log.i(TAG, "Selected model: $uri")

            uri?.let {
                handleSelectedModel(it)
            }
        }

    private fun handleSelectedModel(uri: Uri) {

        userActionFab.isEnabled = false
        userInputEt.isEnabled = false
        userInputEt.hint = "GGUF o‘qilmoqda..."

        ggufTv.text = "Reading selected model..."

        lifecycleScope.launch(Dispatchers.IO) {

            try {

                val metadata = contentResolver
                    .openInputStream(uri)
                    ?.use {
                        GgufMetadataReader.create()
                            .readStructuredMetadata(it)
                    }
                    ?: throw IllegalStateException(
                        "Modelni o‘qib bo‘lmadi"
                    )

                withContext(Dispatchers.Main) {
                    ggufTv.text = metadata.toString()
                }

                val modelName =
                    metadata.filename() + FILE_EXTENSION_GGUF

                val modelFile = contentResolver
                    .openInputStream(uri)
                    ?.use {
                        ensureModelFile(modelName, it)
                    }
                    ?: throw IllegalStateException(
                        "Model faylini nusxalab bo‘lmadi"
                    )

                withContext(Dispatchers.Main) {
                    userInputEt.hint = "Model yuklanmoqda..."
                }

                engine.loadModel(modelFile.absolutePath)

                preferences.edit()
                    .putString(
                        KEY_MODEL_PATH,
                        modelFile.absolutePath
                    )
                    .apply()

                withContext(Dispatchers.Main) {

                    setModelReady(modelFile)

                    Toast.makeText(
                        this@MainActivity,
                        "Model muvaffaqiyatli yuklandi!",
                        Toast.LENGTH_SHORT
                    ).show()
                }

            } catch (e: CancellationException) {
                throw e

            } catch (e: Exception) {

                Log.e(TAG, "Model loading failed", e)

                withContext(Dispatchers.Main) {

                    showModelSelection()

                    Toast.makeText(
                        this@MainActivity,
                        "Model xatosi: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private suspend fun ensureModelFile(
        modelName: String,
        input: InputStream
    ): File = withContext(Dispatchers.IO) {

        val directory = ensureModelsDirectory()
        val file = File(directory, modelName)

        if (file.exists() && file.length() > 0L) {
            return@withContext file
        }

        val temporaryFile =
            File(directory, "$modelName.part")

        temporaryFile.delete()

        FileOutputStream(temporaryFile).use {
            input.copyTo(it)
        }

        if (file.exists()) {
            file.delete()
        }

        if (!temporaryFile.renameTo(file)) {
            temporaryFile.delete()

            throw IllegalStateException(
                "Model faylini saqlab bo‘lmadi"
            )
        }

        file
    }

    // =========================
    // OPEN TXT FILE
    // =========================

    private val openTextFile =
        registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->

            if (uri != null) {
                readTextFile(uri)
            }
        }

    // =========================
    // SAVE TXT FILE
    // =========================

    private val saveTextFile =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument(
                "text/plain"
            )
        ) { uri ->

            if (uri != null) {

                lifecycleScope.launch(Dispatchers.IO) {

                    try {

                        contentResolver
                            .openOutputStream(uri)
                            ?.use { output ->
                                output.write(
                                    currentDocumentText.toByteArray(
                                        Charsets.UTF_8
                                    )
                                )
                            }
                            ?: throw IllegalStateException(
                                "Faylni saqlab bo‘lmadi"
                            )

                        withContext(Dispatchers.Main) {

                            Toast.makeText(
                                this@MainActivity,
                                "TXT fayl saqlandi!",
                                Toast.LENGTH_SHORT
                            ).show()
                        }

                    } catch (e: Exception) {

                        Log.e(TAG, "TXT save failed", e)

                        withContext(Dispatchers.Main) {

                            Toast.makeText(
                                this@MainActivity,
                                "Saqlash xatosi: ${e.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }

    // =========================
    // READ TXT FILE
    // =========================

    private fun readTextFile(uri: Uri) {

        lifecycleScope.launch(Dispatchers.IO) {

            try {

                val text = contentResolver
                    .openInputStream(uri)
                    ?.use {
                        it.bufferedReader(
                            Charsets.UTF_8
                        ).readText()
                    }
                    ?: throw IllegalStateException(
                        "Faylni o‘qib bo‘lmadi"
                    )

                val fileName = uri.lastPathSegment
                    ?.substringAfterLast('/')
                    ?.substringAfterLast(':')
                    ?.takeIf { it.endsWith(".txt", true) }
                    ?: "edited_document.txt"

                withContext(Dispatchers.Main) {

                    currentDocumentText = text
                    currentDocumentName = fileName

                    showTextEditor()
                }

            } catch (e: Exception) {

                Log.e(TAG, "TXT read failed", e)

                withContext(Dispatchers.Main) {

                    Toast.makeText(
                        this@MainActivity,
                        "Faylni o‘qishda xato: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    // =========================
    // TXT EDITOR
    // =========================

    private fun showTextEditor() {

        val editor = EditText(this).apply {

            setText(currentDocumentText)

            setTextColor(Color.WHITE)
            setHintTextColor(0xFF87909D.toInt())

            hint = "Fayl matni..."
            textSize = 15f

            inputType =
                InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

            minLines = 12
            maxLines = 20

            setPadding(24, 20, 24, 20)
            setBackgroundColor(0xFF171C24.toInt())
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("TXT faylni tahrirlash")
            .setView(editor)
            .setPositiveButton("Saqlash", null)
            .setNegativeButton("Yopish", null)
            .create()

        dialog.setOnShowListener {

            dialog.window?.setBackgroundDrawableResource(
                android.R.color.background_dark
            )

            dialog.getButton(
                AlertDialog.BUTTON_POSITIVE
            )?.setTextColor(0xFF80A9FF.toInt())

            dialog.getButton(
                AlertDialog.BUTTON_NEGATIVE
            )?.setTextColor(0xFFB5BFCC.toInt())

            dialog.getButton(
                AlertDialog.BUTTON_POSITIVE
            )?.setOnClickListener {

                currentDocumentText =
                    editor.text.toString()

                saveTextFile.launch(
                    currentDocumentName
                )

                dialog.dismiss()
            }
        }

        dialog.show()
    }

    // =========================
    // AI CHAT
    // =========================

    private fun handleUserInput() {

        val userMsg = userInputEt.text
            .toString()
            .trim()

        if (userMsg.isEmpty()) {

            Toast.makeText(
                this,
                "Xabar yozing!",
                Toast.LENGTH_SHORT
            ).show()

            return
        }

        userInputEt.text = null

        userInputEt.isEnabled = false
        userActionFab.isEnabled = false

        messages.add(
            Message(
                UUID.randomUUID().toString(),
                userMsg,
                true
            )
        )

        lastAssistantMsg.clear()

        messages.add(
            Message(
                UUID.randomUUID().toString(),
                "",
                false
            )
        )

        messageAdapter.notifyDataSetChanged()
        saveMessages()

        generationJob =
            lifecycleScope.launch(Dispatchers.Default) {

                try {

                    engine.sendUserPrompt(userMsg)
                        .onCompletion {

                            withContext(Dispatchers.Main) {

                                saveMessages()

                                userInputEt.isEnabled =
                                    isModelReady

                                userActionFab.isEnabled = true

                                messageAdapter.notifyDataSetChanged()
                            }
                        }
                        .collect { token ->

                            withContext(Dispatchers.Main) {

                                val messageCount = messages.size

                                if (
                                    messageCount > 0 &&
                                    !messages[messageCount - 1].isUser
                                ) {

                                    val updatedMessage =
                                        messages
                                            .removeAt(
                                                messageCount - 1
                                            )
                                            .copy(
                                                content =
                                                    lastAssistantMsg
                                                        .append(token)
                                                        .toString()
                                            )

                                    messages.add(updatedMessage)

                                    messageAdapter.notifyItemChanged(
                                        messages.size - 1
                                    )
                                }
                            }
                        }

                } catch (e: CancellationException) {
                    throw e

                } catch (e: Exception) {

                    Log.e(TAG, "Generation failed", e)

                    withContext(Dispatchers.Main) {

                        Toast.makeText(
                            this@MainActivity,
                            "AI xatosi: ${e.message}",
                            Toast.LENGTH_LONG
                        ).show()

                        userInputEt.isEnabled = isModelReady
                        userActionFab.isEnabled = isModelReady
                    }
                }
            }
    }

    // =========================
    // SAVE CHAT HISTORY
    // =========================

    private fun saveMessages() {

        try {

            val jsonArray = JSONArray()

            messages.forEach { message ->

                val jsonObject
