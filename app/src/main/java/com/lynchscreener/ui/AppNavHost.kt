package com.lynchscreener.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Leaderboard
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lynchscreener.di.AppContainer
import com.lynchscreener.ui.detail.DetailViewModel
import com.lynchscreener.ui.portfolio.PortfolioViewModel
import com.lynchscreener.ui.ranking.RankingViewModel
import com.lynchscreener.ui.screens.PortfolioScreen
import com.lynchscreener.ui.screens.RankingScreen
import com.lynchscreener.ui.screens.StockDetailScreen
import com.lynchscreener.ui.screens.SyncScreen
import com.lynchscreener.ui.sync.SyncViewModel
import com.lynchscreener.ui.theme.LocalLynchColors

private object Routes {
    const val RANKING = "ranking"
    const val SYNC = "sync"
    const val PORTFOLIO = "portfolio"
    const val DETAIL = "detail/{ticker}"

    fun detail(ticker: String) = "detail/$ticker"
}

private data class BottomTab(
    val route: String,
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
)

@Composable
fun AppNavHost(container: AppContainer) {
    val navController = rememberNavController()
    val factory = remember(container) { AppViewModelFactory(container) }
    val colors = LocalLynchColors.current

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val tabs = remember {
        listOf(
            BottomTab(Routes.RANKING, "Ranking", Icons.Rounded.Leaderboard),
            BottomTab(Routes.SYNC, "Sincronizar", Icons.Rounded.Sync),
            BottomTab(Routes.PORTFOLIO, "Carteira", Icons.Rounded.PieChart),
        )
    }
    val showBottomBar = tabs.any { it.route == currentRoute }

    Scaffold(
        containerColor = colors.background,
        bottomBar = {
            if (showBottomBar) {
                Column {
                    HorizontalDivider(thickness = 1.dp, color = colors.borderSubtle)
                    NavigationBar(
                        containerColor = colors.surfaceCard,
                        tonalElevation = 0.dp,
                    ) {
                        tabs.forEach { tab ->
                            NavigationBarItem(
                                selected = currentRoute == tab.route,
                                onClick = {
                                    if (currentRoute != tab.route) {
                                        navController.navigate(tab.route) {
                                            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                            launchSingleTop = true
                                            restoreState = true
                                        }
                                    }
                                },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = {
                                    Text(
                                        tab.label,
                                        style = androidx.compose.material3.MaterialTheme.typography.labelMedium,
                                        fontWeight = if (currentRoute == tab.route) {
                                            androidx.compose.ui.text.font.FontWeight.Bold
                                        } else {
                                            androidx.compose.ui.text.font.FontWeight.Medium
                                        },
                                    )
                                },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = colors.accentPrimary,
                                    selectedTextColor = colors.textPrimary,
                                    indicatorColor = colors.accentPrimary.copy(alpha = 0.14f),
                                    unselectedIconColor = colors.textMuted,
                                    unselectedTextColor = colors.textMuted,
                                ),
                            )
                        }
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.RANKING,
            enterTransition = { EnterTransition.None },
            exitTransition = { ExitTransition.None },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None },
            modifier = Modifier.padding(padding),
        ) {
            composable(Routes.RANKING) {
                val vm: RankingViewModel = viewModel(factory = factory)
                RankingScreen(
                    viewModel = vm,
                    onCompanyClick = { navController.navigate(Routes.detail(it)) },
                )
            }
            composable(Routes.SYNC) {
                val vm: SyncViewModel = viewModel(factory = factory)
                SyncScreen(viewModel = vm)
            }
            composable(Routes.PORTFOLIO) {
                val vm: PortfolioViewModel = viewModel(factory = factory)
                PortfolioScreen(
                    viewModel = vm,
                    onCompanyClick = { navController.navigate(Routes.detail(it)) },
                )
            }
            composable(
                route = Routes.DETAIL,
                arguments = listOf(navArgument("ticker") { type = NavType.StringType }),
                enterTransition = { fadeIn(tween(120)) },
                exitTransition = { fadeOut(tween(100)) },
                popEnterTransition = { EnterTransition.None },
                popExitTransition = { fadeOut(tween(100)) },
            ) {
                val vm: DetailViewModel = viewModel(factory = factory)
                StockDetailScreen(viewModel = vm, onBack = { navController.popBackStack() })
            }
        }
    }
}
