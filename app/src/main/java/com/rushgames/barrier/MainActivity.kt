package com.rushgames.barrier

import android.os.Bundle
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.rushgames.barrier.ui.navigation.BarrierNavHost
import com.rushgames.barrier.ui.navigation.bottomNavItems
import com.rushgames.barrier.ui.theme.BarrierTheme
import dagger.hilt.android.AndroidEntryPoint
import androidx.lifecycle.lifecycleScope
import com.rushgames.barrier.data.model.SessionStatus
import com.rushgames.barrier.data.repository.SessionRepository
import com.rushgames.barrier.service.BlockingService
import com.rushgames.barrier.util.DeviceAdminManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var sessionRepository: SessionRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Recover enforcement if the user manually reopens Barrier after Android
        // force-stopped the app. A force-stop cancels alarms and services.
        lifecycleScope.launch {
            val activeSession = withContext(Dispatchers.IO) {
                sessionRepository.getActiveSessionOnce()
            }
            if ((activeSession != null && activeSession.status == SessionStatus.ACTIVE) || DeviceAdminManager.isDeviceOwner(this@MainActivity)) {
                val serviceIntent = Intent(this@MainActivity, BlockingService::class.java).apply {
                    action = BlockingService.ACTION_START
                }
                runCatching { startForegroundService(serviceIntent) }
            }
        }
        setContent {
            BarrierTheme {
                BarrierApp()
            }
        }
    }
}

@Composable
private fun BarrierApp() {
    val navController = rememberNavController()
    val currentBackStack by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStack?.destination?.route

    // Show bottom nav only on top-level screens
    val topLevelRoutes = bottomNavItems.map { it.route }
    val showBottomNav = topLevelRoutes.any { currentRoute == it }

    Scaffold(
        bottomBar = {
            if (showBottomNav) {
                BarrierBottomNavigation(
                    currentRoute = currentRoute,
                    onNavigate = { route ->
                        navController.navigate(route) {
                            popUpTo(navController.graph.startDestinationId) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        BarrierNavHost(
            navController = navController,
            modifier = Modifier.padding(innerPadding)
        )
    }
}

@Composable
private fun BarrierBottomNavigation(
    currentRoute: String?,
    onNavigate: (String) -> Unit
) {
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surface,
        tonalElevation = androidx.compose.ui.unit.Dp.Unspecified
    ) {
        bottomNavItems.forEach { item ->
            val isSelected = currentRoute == item.route
            NavigationBarItem(
                selected = isSelected,
                onClick = { onNavigate(item.route) },
                icon = {
                    Icon(
                        imageVector = if (isSelected) item.selectedIcon else item.icon,
                        contentDescription = item.label
                    )
                },
                label = {
                    Text(
                        text = item.label,
                        style = MaterialTheme.typography.labelSmall
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primaryContainer
                )
            )
        }
    }
}
