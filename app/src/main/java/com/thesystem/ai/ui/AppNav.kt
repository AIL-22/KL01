@file:OptIn(ExperimentalMaterial3Api::class)

package com.thesystem.ai.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.thesystem.ai.R

private class Tab(val route: String, val label: Int, val icon: ImageVector)

private val tabs = listOf(
    Tab("home", R.string.nav_home, Icons.Default.Home),
    Tab("chat", R.string.nav_chat, Icons.Default.Chat),
    Tab("tasks", R.string.nav_tasks, Icons.Default.TaskAlt),
    Tab("habits", R.string.nav_habits, Icons.Default.Repeat),
    Tab("more", R.string.nav_more, Icons.Default.MoreHoriz)
)
private val topRoutes = setOf("home", "chat", "tasks", "habits", "more")

@Composable
fun AppNav() {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val dest = entry?.destination
    fun go(route: String) = nav.navigate(route) {
        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true; restoreState = true
    }
    val back: () -> Unit = { nav.popBackStack() }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            NavigationBar {
                tabs.forEach { t ->
                    val selected = dest?.hierarchy?.any { it.route == t.route } == true ||
                        (t.route == "more" && dest?.route != null && dest.route !in topRoutes)
                    NavigationBarItem(selected = selected, onClick = { go(t.route) },
                        icon = { Icon(t.icon, null) }, label = { Text(stringResource(t.label)) })
                }
            }
        }
    ) { inner ->
        NavHost(nav, startDestination = "home", modifier = Modifier.padding(bottom = inner.calculateBottomPadding())
            .consumeWindowInsets(PaddingValues(bottom = inner.calculateBottomPadding()))) {
            composable("home") { HomeScreen(onOpen = { go(it) }) }
            composable("chat") { ChatScreen() }
            composable("tasks") { TasksScreen() }
            composable("habits") { HabitsScreen() }
            composable("more") { MoreScreen(onOpen = { nav.navigate(it) }) }
            composable("goals") { GoalsScreen(back) }
            composable("study") { StudyScreen(back) }
            composable("reports") { ReportsScreen(back) }
            composable("reminders") { RemindersScreen(back) }
            composable("websites") { WebsitesScreen(back) }
            composable("memory") { MemoryScreen(back) }
            composable("settings") { SettingsScreen(back, onOpen = { nav.navigate(it) }) }
            composable("keys") { ApiKeysScreen(back) }
        }
    }
}

@Composable
private fun MoreScreen(onOpen: (String) -> Unit) {
    val items = listOf(
        Triple("goals", R.string.nav_goals, Icons.Default.Flag),
        Triple("study", R.string.nav_study, Icons.Default.School),
        Triple("reports", R.string.nav_reports, Icons.Default.BarChart),
        Triple("reminders", R.string.nav_reminders, Icons.Default.Alarm),
        Triple("websites", R.string.nav_websites, Icons.Default.Public),
        Triple("memory", R.string.nav_memory, Icons.Default.Psychology),
        Triple("settings", R.string.nav_settings, Icons.Default.Settings)
    )
    AppScaffold(stringResource(R.string.nav_more)) { pad ->
        ScreenList(pad) {
            items.forEach { (route, label, icon) ->
                item {
                    InfoCard(Modifier.clickable { onOpen(route) }) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                        }
                    }
                }
            }
        }
    }
}
