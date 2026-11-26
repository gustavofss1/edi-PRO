package com.edipro.videoeditor

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
                val toastMsg by viewModel.toastMessage.collectAsState()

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
                        onCreateNewProject = viewModel::createNewProject,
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
