package com.rushgames.barrier.ui.screens.settings

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.material3.Icon

@Composable
fun SubscriptionScreen(
    onBack: () -> Unit,
    onNavigateAuth: () -> Unit,
    viewModel: SubscriptionViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshPurchases() }

    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("Barrier Premium", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("One subscription. Full access to Barrier's focus and protection features.")
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(Icons.Outlined.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text("14-day full-access trial", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Then yearly billing through Google Play. The trial is available only when Google Play returns an eligible 14-day offer.")
                state.price?.let { Text("Then $it / year", style = MaterialTheme.typography.titleMedium) }
            }
        }
        if (state.isLoading) CircularProgressIndicator()
        if (state.isSignedIn) {
            Text(
                "Signed in${state.accountEmail?.takeIf { it.isNotBlank() }?.let { " as $it" }.orEmpty()}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Sign in required", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Connect a Firebase account before starting a trial or restoring a purchase. Guest profiles cannot own subscriptions, and purchases are linked to the signed-in account after server verification.")
                    Button(onClick = onNavigateAuth, modifier = Modifier.fillMaxWidth()) {
                        Text("Sign in / Create account")
                    }
                }
            }
        }
        state.message?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Button(
            onClick = {
                val activity = context as? Activity
                if (activity != null) viewModel.startPurchase(activity)
            },
            enabled = state.isSignedIn && !state.isLoading && !state.isPurchasing && state.trialAvailable,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (state.isPurchasing) "Verifying…" else "Start 14-day trial")
        }
        TextButton(
            onClick = viewModel::refreshPurchases,
            enabled = state.isSignedIn && !state.isPurchasing,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Restore / Refresh purchases") }
        if (state.entitlement.grantsFullAccess()) {
            Text("Premium access is active: ${state.entitlement.status}.", color = MaterialTheme.colorScheme.primary)
        } else {
            Text("Premium access is granted only after server verification.")
        }
        TextButton(onClick = onBack) { Text("Back to Settings") }
    }
}
