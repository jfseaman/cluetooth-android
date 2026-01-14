package edu.ucsd.sysnet.cluetoothscanner.service

import android.content.Context
import android.provider.Settings
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.google.firebase.storage.FirebaseStorage
import edu.ucsd.sysnet.cluetoothscanner.utils.CompressionUtils
import edu.ucsd.sysnet.cluetoothscanner.utils.EncryptionUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class UploadWorker(
    private val context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {
    
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            Log.i(TAG, "Starting upload worker")
            
            val filesToUpload = findFilesToUpload()
            if (filesToUpload.isEmpty()) {
                Log.i(TAG, "No files to upload")
                return@withContext Result.success()
            }
            
            Log.i(TAG, "Found ${filesToUpload.size} files to upload")
            
            var successCount = 0
            var failCount = 0
            
            filesToUpload.forEach { file ->
                try {
                    val success = processAndUploadFile(file)
                    if (success) {
                        successCount++
                        markFileAsUploaded(file)
                    } else {
                        failCount++
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to upload file: ${file.name}", e)
                    failCount++
                }
            }
            
            Log.i(TAG, "Upload completed: $successCount success, $failCount failed")
            
            if (failCount > 0) {
                Result.retry()
            } else {
                Result.success()
            }
            
        } catch (e: Exception) {
            Log.e(TAG, "Upload worker failed", e)
            Result.failure()
        }
    }
    
    private fun findFilesToUpload(): List<File> {
        val filesDir = context.filesDir
        return filesDir.listFiles { _, name ->
            name.endsWith(".jsonl.zst") && !name.endsWith(".uploaded")
        }?.toList() ?: emptyList()
    }
    
    private suspend fun processAndUploadFile(file: File): Boolean {
        return try {
            // Read the compressed JSONL file (already compressed by StorageService)
            val compressedData = FileInputStream(file).use { fis ->
                fis.readBytes()
            }
            Log.d(TAG, "Read compressed file ${file.name}: ${compressedData.size} bytes")
            
            // Encrypt the compressed data in-memory only (never store encrypted data)
            val encryptedData = EncryptionUtils.encryptData(compressedData)
            Log.d(TAG, "Encrypted ${file.name}: ${compressedData.size} -> ${encryptedData.size} bytes")
            
            // Upload directly from memory (no temporary encrypted file)
            val uploadSuccess = uploadToStorage(encryptedData, file)
            
            if (uploadSuccess) {
                Log.i(TAG, "Successfully uploaded: ${file.name}")
                true
            } else {
                Log.e(TAG, "Failed to upload: ${file.name}")
                false
            }
            
        } catch (e: Exception) {
            Log.e(TAG, "Error processing file: ${file.name}", e)
            false
        }
    }
    
    private suspend fun uploadToStorage(encryptedData: ByteArray, originalFile: File): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val deviceId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
                val timestamp = Instant.now().atOffset(ZoneOffset.UTC).format(DateTimeFormatter.ISO_INSTANT).replace(":", "-")
                val appVersion = context.packageManager.getPackageInfo(context.packageName, 0).versionName
                
                val encryptedFileName = "${timestamp}_${deviceId}_${appVersion}.jsonl.zst.encrypted"
                Log.i(TAG, "Uploading encrypted data to Firebase Storage: $encryptedFileName (${encryptedData.size} bytes)")
                
                val storageRef = FirebaseStorage.getInstance().reference
                val fileRef = storageRef.child("scans/$encryptedFileName")
                
                val uploadTask = fileRef.putBytes(encryptedData)
                uploadTask.await()
                
                Log.i(TAG, "Successfully uploaded to Firebase Storage: $encryptedFileName")
                true
                
            } catch (e: Exception) {
                Log.e(TAG, "Failed to upload to Firebase Storage: ${originalFile.name}", e)
                false
            }
        }
    }
    
    private fun markFileAsUploaded(file: File) {
        try {
            val uploadedFile = File(file.parent, "${file.nameWithoutExtension}.uploaded")
            val renamed = file.renameTo(uploadedFile)
            if (renamed) {
                Log.d(TAG, "Marked file as uploaded: ${file.name} -> ${uploadedFile.name}")
            } else {
                Log.e(TAG, "Failed to rename file: ${file.name}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to mark file as uploaded: ${file.name}", e)
        }
    }
    
    companion object {
        private const val TAG = "UploadWorker"
        const val WORK_NAME = "upload_ble_data"
    }
}