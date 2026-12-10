package com.edipro.videoeditor

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.edipro.videoeditor.ui.EditorScreen
import com.edipro.videoeditor.ui.ProjectsHomeScreen
import com.edipro.videoeditor.ui.theme.EdiProTheme
import com.edipro.videoeditor.viewmodel.EditorViewModel

class MainActivity : ComponentActivity() {

    private val viewModel: EditorViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            EdiProTheme {
                val isInEditor by viewModel.isInEditor.collectAsState()
                val savedProjects by viewModel.savedProjects.collectAsState()
                val updateState by viewModel.updateState.collectAsState()
                val bulkAiState by viewModel.bulkAiDownloadState.collectAsState()
                val toastMsg by viewModel.toastMessage.collectAsState()
                var pendingExportProjectId by remember { mutableStateOf<String?>(null) }

                val importBundleLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        viewModel.importPortableProjectBundle(uri)
                    }
                }

                val exportBundleLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.CreateDocument("application/zip")
                ) { uri ->
                    val pid = pendingExportProjectId
                    pendingExportProjectId = null
                    if (uri != null && pid != null) {
                        viewModel.exportPortableProjectBundle(pid, uri)
                    }
                }

                LaunchedEffect(toastMsg, isInEditor) {
                    if (!isInEditor && toastMsg != null) {
                        Toast.makeText(this@MainActivity, toastMsg, Toast.LENGTH_SHORT).show()
                        viewModel.consumeToast()
                    }
                }

                BackHandler(enabled = isInEditor) {
                    viewModel.returnToProjectsHome()
                }

                if (isInEditor) {
                    EditorScreen(viewModel = viewModel)
                } else {
                    ProjectsHomeScreen(
                        projects = savedProjects,
                        updateState = updateState,
                        bulkAiState = bulkAiState,
                        onStartBulkAiDownload = viewModel::startBulkAiDownload,
                        onCancelBulkAiDownload = viewModel::cancelBulkAiDownload,
                        onCheckForUpdates = { viewModel.checkForAppUpdates(manual = true) },
                        onInstallUpdate = viewModel::startAppUpdateDownloadAndInstall,
                        onDismissUpdate = viewModel::dismissUpdateBanner,
                        onCreateNewProject = viewModel::createNewProject,
                        onImportProjectBundle = {
                            importBundleLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                        },
                        onExportProjectBundle = { summary ->
                            pendingExportProjectId = summary.projectId
                            val safeName = summary.projectName.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "projeto" }
                            exportBundleLauncher.launch("${safeName}.edipro.zip")
                        },
                        onOpenProject = viewModel::openSavedProject,
                        onRenameProject = viewModel::renameSavedProject,
                        onDuplicateProject = viewModel::duplicateSavedProject,
                        onDeleteProject = viewModel::deleteSavedProject
                    )
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        viewModel.saveCurrentProjectIfOpen()
    }
}
