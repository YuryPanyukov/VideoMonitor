package Code_SyS.videomonitor

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import Code_SyS.videomonitor.client.ClientScreen
import Code_SyS.videomonitor.observer.ObserverScreen
import Code_SyS.videomonitor.ui.OnboardingScreen
import Code_SyS.videomonitor.ui.RoleSelectionScreen
import Code_SyS.videomonitor.ui.theme.VideoMonitorTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            VideoMonitorTheme {
                RadioNannyRoot()
            }
        }
    }
}

@Composable
fun RadioNannyRoot(appViewModel: AppViewModel = viewModel()) {
    val role by appViewModel.role.collectAsStateWithLifecycle()
    val onboardingDone by appViewModel.onboardingDone.collectAsStateWithLifecycle()
    when (onboardingDone) {
        null -> LoadingScreen()
        false -> OnboardingScreen(onFinish = { appViewModel.setOnboardingDone(true) })
        true -> when (role) {
            AppViewModel.LOADING -> LoadingScreen()
            "" -> RoleSelectionScreen(onSelectRole = { appViewModel.setRole(it) })
            "observer" -> ObserverScreen(onChangeRole = { appViewModel.setRole("") })
            "client" -> ClientScreen(onChangeRole = { appViewModel.setRole("") })
            else -> RoleSelectionScreen(onSelectRole = { appViewModel.setRole(it) })
        }
    }
}

@Composable
private fun LoadingScreen() {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator()
    }
}
