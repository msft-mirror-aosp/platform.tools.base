/*
 * Copyright (C) 2024 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.backup

import com.android.backup.BackupResult.Success
import com.android.backup.BackupResult.WithoutAppData
import com.android.backup.BackupService.Companion.APP_DATA_FILE
import com.android.backup.BackupService.Companion.AUTH_DATA_FILE
import com.android.backup.BackupService.Companion.METADATA_FILE
import com.android.backup.BackupService.Companion.PERMISSIONS_FILE
import com.android.backup.BackupService.Companion.PERMISSION_REGEX
import com.android.backup.BackupService.Companion.PM_DATA_FILE
import com.android.backup.BackupService.Companion.PROPERTY_APPLICATION_ID
import com.android.backup.BackupService.Companion.PROPERTY_BACKUP_TYPE
import com.android.backup.BackupService.Companion.TOKEN_FILE
import com.android.backup.BackupService.Companion.getMetaData
import com.android.backup.BackupService.Companion.getRestoreToken
import com.android.backup.ErrorCode.APP_NOT_DEBUGGABLE
import com.android.backup.ErrorCode.APP_NOT_INSTALLED
import com.android.backup.ErrorCode.BACKUP_NOT_ENABLED
import com.android.backup.ErrorCode.INVALID_BACKUP_FILE
import com.android.backup.ErrorCode.READ_CONTENT_FAILED
import com.android.backup.ErrorCode.WRITE_CONTENT_FAILED
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.Properties
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.outputStream
import kotlin.io.path.pathString
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CONTENT_URI = "content://com.google.android.gms.fileprovider/backup_testing_flows/"

internal class BackupServiceImpl(
  private val factory: AdbServicesFactory,
  private val createTempFile: () -> Path = { Files.createTempFile("", ".backup") },
) : BackupService {

  override suspend fun backup(
    serialNumber: String,
    applicationId: String,
    type: BackupType,
    backupFile: Path,
    listener: BackupProgressListener?,
  ): BackupResult {
    val adbServices = factory.createAdbServices(serialNumber, listener, BACKUP_STEPS)
    var createdTempFile: Path? = null
    return try {
      with(adbServices) {
        val tempFile = createTempFile().also { createdTempFile = it }
        val user = getCurrentUser()
        val appInfo =
          getAppInfo(applicationId, withPermissions = true, user)
            ?: throw BackupException(APP_NOT_INSTALLED, "Application '$applicationId' is not installed")

        if (!appInfo.debuggable) {
          throw BackupException(APP_NOT_DEBUGGABLE, "Application '$applicationId' is not debuggable")
        }
        waitForBackupManager(user)
        // Backup is always handled by the D2D transport
        withSetup(BackupTransport.D2D, user) {
          reportProgress("Initializing backup transport")
          val initOk = initializeTransport(BackupTransport.D2D.className, user)
          try {
            reportProgress("Running backup")
            backupNow(applicationId, type, initOk, user)
            val permissions = appInfo.grantedPermissions
            reportProgress("Fetching backup")
            pullBackup(adbServices, BackupMetadata(applicationId, type), permissions, tempFile, user)
          } finally {
            reportCleanupProgress("Cleaning up")
          }
        }
        reportProgress("Done")
        val result =
          when {
            appInfo.backupEnabled -> Success
            tempFile.hasAuthData() -> WithoutAppData
            else ->
              BackupException(BACKUP_NOT_ENABLED, "No data was generated in backup since allowBackup property is false").toBackupResult()
          }
        if (result !is BackupResult.Error) {
          backupFile.parent?.createDirectories()
          Files.move(tempFile, backupFile, REPLACE_EXISTING)
          createdTempFile = null
        }
        result
      }
    } catch (e: Throwable) {
      // Callers inspect BackupResult.Error.throwable (including CancellationException).
      e.toBackupResult()
    } finally {
      createdTempFile?.let {
        try {
          Files.deleteIfExists(it)
        } catch (_: IOException) {}
      }
    }
  }

  override suspend fun restore(serialNumber: String, backupFile: Path, listener: BackupProgressListener?): BackupResult {
    return try {
      val adbServices = factory.createAdbServices(serialNumber, listener, RESTORE_STEPS)

      with(adbServices) {
        try {
          ZipFile(backupFile.pathString).use { zip ->
            val metadata = zip.getMetaData()
            val applicationId = metadata.applicationId
            val user = getCurrentUser()
            val appInfo =
              getAppInfo(applicationId, withPermissions = false, user = user)
                ?: throw BackupException(APP_NOT_INSTALLED, "Application '$applicationId' is not installed on the device")

            if (!appInfo.debuggable) {
              throw BackupException(APP_NOT_DEBUGGABLE, "Application '$applicationId' is not debuggable")
            }

            waitForBackupManager(user)
            // Restore is always handled by the Cloud transport
            withSetup(BackupTransport.D2D, user) {
              reportProgress("Initializing backup transport")
              val initOk = initializeTransport(BackupTransport.D2D.className, user)
              setTransport(BackupTransport.CLOUD, user)
              val token = zip.getRestoreToken()
              reportProgress("Pushing backup file")
              pushBackup(zip, user)
              reportProgress("Clearing app data")
              clearAppData(applicationId, user)
              reportProgress("Restoring $applicationId")
              restore(token, applicationId, metadata.backupType, initOk, user)
              reportProgress("Restoring $applicationId permissions")
              zip.getPermissions().forEach { permission -> grantPermission(applicationId, permission, user) }
            }
          }
        } catch (e: IOException) {
          throw BackupException(INVALID_BACKUP_FILE, "File ${backupFile.pathString} is not a valid backup file", e)
        }
        reportProgress("Done")
        Success
      }
    } catch (e: Throwable) {
      // Callers inspect BackupResult.Error.throwable (including CancellationException).
      e.toBackupResult()
    }
  }

  override suspend fun sendUpdateGmsIntent(serialNumber: String): BackupResult {
    return try {
      factory.createAdbServices(serialNumber, null, 1).sendUpdateGmsIntent()
      Success
    } catch (e: Throwable) {
      e.toBackupResult()
    }
  }

  override suspend fun getForegroundApplicationId(serialNumber: String): String {
    return factory.createAdbServices(serialNumber, null, 1).getForegroundApplicationId()
  }

  override suspend fun isInstalled(serialNumber: String, applicationId: String): Boolean {
    val adbServices = factory.createAdbServices(serialNumber, null, 1)
    return adbServices.getAppInfo(applicationId, user = adbServices.getCurrentUser()) != null
  }

  override suspend fun isBackupEnabled(serialNumber: String, applicationId: String): Boolean {
    val adbServices = factory.createAdbServices(serialNumber, null, 1)
    return adbServices.getAppInfo(applicationId, user = adbServices.getCurrentUser())?.backupEnabled == true
  }

  override suspend fun isPlayStoreInstalled(serialNumber: String): Boolean {
    return factory.createAdbServices(serialNumber, null, 1).isPlayStoreInstalled()
  }

  override suspend fun getDebuggableApps(serialNumber: String): List<String> {
    return factory.createAdbServices(serialNumber, null, 1).getDebuggableApps()
  }

  private suspend fun pullBackup(
    adbServices: AdbServices,
    metadata: BackupMetadata,
    permissions: List<String>,
    backupFile: Path,
    user: String,
  ) {
    // The files are pulled concurrently into a temporary directory, and then added to the backup file in this order.
    val names = listOf(TOKEN_FILE, PM_DATA_FILE, APP_DATA_FILE, AUTH_DATA_FILE)
    val dir = Files.createTempDirectory("backup")
    try {
      coroutineScope { names.forEach { launch { adbServices.pullFile(it, dir.resolve(it), user) } } }
      ZipOutputStream(backupFile.outputStream()).use { zip ->
        withContext(adbServices.ioContext) {
          names.forEach {
            zip.putNextEntry(ZipEntry(it))
            Files.copy(dir.resolve(it), zip)
          }
        }
        zip.putMetadata(adbServices, metadata)
        zip.putPermissions(adbServices, permissions)
      }
    } finally {
      dir.toFile().deleteRecursively()
    }
  }

  private suspend fun AdbServices.pushBackup(zip: ZipFile, user: String) {
    // The files are pushed concurrently.
    coroutineScope {
      launch { pushFileFromZip(zip, TOKEN_FILE, user) }
      launch { pushFileFromZip(zip, PM_DATA_FILE, user) }
      launch { pushFileFromZip(zip, APP_DATA_FILE, user) }
      val authEntry: ZipEntry? = zip.getEntry(AUTH_DATA_FILE)
      if (authEntry != null) {
        // Backup files from older version will not have the auth file and backups
        launch {
          try {
            pushFileFromZip(zip, AUTH_DATA_FILE, user)
          } catch (e: BackupException) {
            // older versions of GmsCore may not have AUTH backup support
            if (e.errorCode != WRITE_CONTENT_FAILED) {
              throw e
            }
          }
        }
      }
    }
  }

  private suspend fun AdbServices.pullFile(name: String, file: Path, user: String) {
    try {
      file.outputStream().use { readContent(it, CONTENT_URI + name, user) }
    } catch (e: BackupException) {
      // older versions of GmsCore may not have AUTH backup support
      if (name != AUTH_DATA_FILE || e.errorCode != READ_CONTENT_FAILED) {
        throw e
      }
    }
  }

  private suspend fun AdbServices.pushFileFromZip(zip: ZipFile, name: String, user: String) {
    withContext(ioContext) { writeContent(zip.getInputStream(zip.getEntry(name)), "$CONTENT_URI$name", user) }
  }

  private suspend fun ZipOutputStream.putMetadata(adbServices: AdbServices, metadata: BackupMetadata) {
    withContext(adbServices.ioContext) {
      putNextEntry(ZipEntry(METADATA_FILE))
      val properties = Properties()
      properties[PROPERTY_APPLICATION_ID] = metadata.applicationId
      properties[PROPERTY_BACKUP_TYPE] = metadata.backupType.name
      properties.store(this@putMetadata, null)
    }
  }

  private suspend fun ZipOutputStream.putPermissions(adbServices: AdbServices, permissions: List<String>) {
    withContext(adbServices.ioContext) {
      putNextEntry(ZipEntry(PERMISSIONS_FILE))
      write(permissions.joinToString("\n") { it }.toByteArray())
    }
  }

  companion object {

    const val BACKUP_STEPS = 10
    const val RESTORE_STEPS = 11
  }
}

private fun Path.hasAuthData(): Boolean {
  return ZipFile(this.pathString).use { it.getEntry(AUTH_DATA_FILE).size > 0 }
}

internal fun ZipFile.getPermissions(): List<String> {
  return try {
    getInputStream(getEntry(PERMISSIONS_FILE)).reader().readLines().filter { it.matches(PERMISSION_REGEX) }
  } catch (_: Exception) {
    emptyList()
  }
}
