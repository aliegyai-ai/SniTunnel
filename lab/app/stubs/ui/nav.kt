package androidx.navigation
open class NavDestination { val route: String? = null; val id = 0 }
class NavGraph : NavDestination() { companion object { fun NavGraph.findStartDestination(): NavDestination = this } }
class NavBackStackEntry { val destination = NavDestination(); val arguments: android.os.Bundle? = null }
class PopUpToBuilder { var saveState = false; var inclusive = false }
class NavOptionsBuilder { var launchSingleTop = false; var restoreState = false; fun popUpTo(id: Int, b: PopUpToBuilder.() -> Unit = {}) {}; fun popUpTo(r: String, b: PopUpToBuilder.() -> Unit = {}) {} }
class NavHostController { val graph = NavGraph(); val currentDestination: NavDestination? = null; fun navigate(r: String) {}; fun navigate(r: String, b: NavOptionsBuilder.() -> Unit) {}; fun popBackStack() = true; fun popBackStack(r: String, inclusive: Boolean) = true }
abstract class NavType<T> { companion object { val StringType = object : NavType<String?>() {}; val IntType = object : NavType<Int>() {} } }
class NamedNavArgument
class NavArgumentBuilder { var type: NavType<*>? = null; var nullable = false; var defaultValue: Any? = null }
fun navArgument(n: String, b: NavArgumentBuilder.() -> Unit) = NamedNavArgument()
class NavGraphBuilder
