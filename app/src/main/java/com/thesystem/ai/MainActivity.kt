package com.thesystem.ai

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.activity.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.thesystem.ai.security.AppSettings
import com.thesystem.ai.security.SettingsValues
import com.thesystem.ai.ui.AppNav
import com.thesystem.ai.ui.SystemTheme
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class MainViewModel @Inject constructor(settings: AppSettings) : ViewModel() {
    val settings: StateFlow<SettingsValues> = settings.flow.stateIn(viewModelScope, SharingStarted.Eagerly, SettingsValues())
}

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val s = vm.settings.collectAsStateWithLifecycle().value
            SystemTheme(s.theme) { AppNav() }
        }
    }
}
