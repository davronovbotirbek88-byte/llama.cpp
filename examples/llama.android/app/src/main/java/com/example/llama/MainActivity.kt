
package com.example.llama

import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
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

    private lateinit var engine: InferenceEngine
    private var generationJob: Job? = null

    private var isModelReady = false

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
            Log.w(TAG, "Ignore back press for simplicity")
        }

        ggufTv = findViewById(R.id.gguf)
        messagesRv = findViewById(R.id.messages)
        userInputEt = findViewById(R.id.user_input)
        userActionFab = findViewById(R.id.fab)

        // Restore previous conversations
        restoreMessages()

        messagesRv.layoutManager =
            LinearLayoutManager(this).apply {
                stackFromEnd = true
            }

        messagesRv.adapter = messageAdapter

        userInputEt.isEnabled = false
        userActionFab.isEnabled = false

        // Initialize engine and automatically load saved model
        initializeEngineAndLoadModel()

        userActionFab.setOnClickListener {
            if (isModelReady) {
                handleUserInput()
            } else {
                getContent.launch(arrayOf("*/*"))
            }
        }
    }

    private fun initializeEngineAndLoadModel() {

        lifecycleScope.launch(Dispatchers.IO) {

            try {

                engine = AiChat.getInferenceEngine(applicationContext)

                // First check previously saved model path
                val savedPath = preferences.getString(
                    KEY_MODEL_PATH,
                    null
                )

                var modelFile = savedPath?.let {
                    File(it).takeIf { file ->
                        file.exists() && file.isFile
                    }
                }

                // If no saved path, look for one existing GGUF file
                if (modelFile == null) {

                    val existingModels = ensureModelsDirectory()
                        .listFiles()
                        ?.filter {
                            it.isFile &&
                            it.extension.equals("gguf", ignoreCase = true)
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

                    withContext(Dispatchers.Main) {
                        userInputEt.hint = "Saved model loading..."
                        ggufTv.text = "Loading saved model..."
                    }

                    Log.i(TAG, "Loading saved model: ${modelFile.absolutePath}")

                    engine.loadModel(modelFile.absolutePath)

                    withContext(Dispatchers.Main) {
                        setModelReady(modelFile!!)
                        Toast.makeText(
                            this@MainActivity,
                            "Model automatically loaded!",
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
                        "Model loading failed: ${e.message}",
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

    private val getContent = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        Log.i(TAG, "Selected file: $uri")
        uri?.let {
            handleSelectedModel(it)
        }
    }

    private fun handleSelectedModel(uri: Uri) {

        userActionFab.isEnabled = false
        userInputEt.isEnabled = false
        userInputEt.hint = "Parsing GGUF..."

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
                        "Cannot read selected model"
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
                        "Cannot copy model file"
                    )

                withContext(Dispatchers.Main) {
                    userInputEt.hint = "Loading model..."
                }

                engine.loadModel(modelFile.absolutePath)

                // Remember model location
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
                        "Model loaded successfully!",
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
                        "Model error: ${e.message}",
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
            Log.i(TAG, "Model already exists: $modelName")
            return@withContext file
        }

        val temporaryFile = File(directory, "$modelName.part")

        Log.i(TAG, "Copying model: $modelName")

        withContext(Dispatchers.Main) {
            userInputEt.hint = "Copying model..."
        }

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
                "Cannot save model file"
            )
        }

        Log.i(TAG, "Model copied successfully")

        file
    }

    private fun handleUserInput() {

        val userMsg = userInputEt.text.toString()

        if (userMsg.isEmpty()) {
            Toast.makeText(
                this,
                "Input message is empty!",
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

        generationJob = lifecycleScope.launch(Dispatchers.Default) {

            engine.sendUserPrompt(userMsg)
                .onCompletion {

                    withContext(Dispatchers.Main) {

                        saveMessages()

                        userInputEt.isEnabled = isModelReady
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
                                messages.removeAt(messageCount - 1)
                                    .copy(
                                        content = lastAssistantMsg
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
        }
    }

    // Save all messages in phone storage
    private fun saveMessages() {

        try {

            val jsonArray = JSONArray()

            messages.forEach { message ->

                val jsonObject = JSONObject()

                jsonObject.put("id", message.id)
                jsonObject.put("content", message.content)
                jsonObject.put("isUser", message.isUser)

                jsonArray.put(jsonObject)
            }

            preferences.edit()
                .putString(
                    KEY_MESSAGES,
                    jsonArray.toString()
                )
                .apply()

        } catch (e: Exception) {
            Log.e(TAG, "Could not save messages", e)
        }
    }

    // Restore previously saved messages
    private fun restoreMessages() {

        try {

            val savedMessages = preferences.getString(
                KEY_MESSAGES,
                null
            ) ?: return

            val jsonArray = JSONArray(savedMessages)

            messages.clear()

            for (i in 0 until jsonArray.length()) {

                val item = jsonArray.getJSONObject(i)

                messages.add(
                    Message(
                        id = item.getString("id"),
                        content = item.getString("content"),
                        isUser = item.getBoolean("isUser")
                    )
                )
            }

            Log.i(TAG, "Restored ${messages.size} messages")

        } catch (e: Exception) {

            Log.e(TAG, "Could not restore messages", e)
            messages.clear()
        }
    }

    @Deprecated(
        "This benchmark doesn't accurately indicate GUI performance expected by app developers"
    )
    private suspend fun runBenchmark(
        modelName: String,
        modelFile: File
    ) = withContext(Dispatchers.Default) {

        Log.i(TAG, "Starts benchmarking $modelName")

        withContext(Dispatchers.Main) {
            userInputEt.hint = "Running benchmark..."
        }

        engine.bench(
            pp = BENCH_PROMPT_PROCESSING_TOKENS,
            tg = BENCH_TOKEN_GENERATION_TOKENS,
            pl = BENCH_SEQUENCE,
            nr = BENCH_REPETITION
        ).let { result ->

            messages.add(
                Message(
                    UUID.randomUUID().toString(),
                    result,
                    false
                )
            )

            withContext(Dispatchers.Main) {
                messageAdapter.notifyDataSetChanged()
                saveMessages()
            }
        }
    }

    private fun ensureModelsDirectory(): File {

        return File(filesDir, DIRECTORY_MODELS).also {

            if (it.exists() && !it.isDirectory) {
                it.delete()
            }

            if (!it.exists()) {
                it.mkdirs()
            }
        }
    }

    override fun onStop() {
        generationJob?.cancel()
        super.onStop()
    }

    override fun onDestroy() {

        if (::engine.isInitialized) {
            engine.destroy()
        }

        super.onDestroy()
    }

    companion object {

        private val TAG = MainActivity::class.java.simpleName

        private const val DIRECTORY_MODELS = "models"
        private const val FILE_EXTENSION_GGUF = ".gguf"

        private const val PREFS_NAME = "ai_assistant_preferences"

        private const val KEY_MODEL_PATH = "saved_model_path"
        private const val KEY_MESSAGES = "saved_messages"

        private const val BENCH_PROMPT_PROCESSING_TOKENS = 512
        private const val BENCH_TOKEN_GENERATION_TOKENS = 128
        private const val BENCH_SEQUENCE = 1
        private const val BENCH_REPETITION = 3
    }
}

fun GgufMetadata.filename() = when {

    basic.name != null -> {

        basic.name?.let { name ->

            basic.sizeLabel?.let { size ->
                "$name-$size"
            } ?: name
        }
    }

    architecture?.architecture != null -> {

        architecture?.architecture?.let { arch ->

            basic.uuid?.let { uuid ->
                "$arch-$uuid"
            } ?: "$arch-${System.currentTimeMillis()}"
        }
    }

    else -> {
        "model-${System.currentTimeMillis().toHexString()}"
    }
}
