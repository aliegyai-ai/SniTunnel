package androidx.lifecycle
interface LifecycleObserver
abstract class Lifecycle { enum class Event { ON_CREATE, ON_START, ON_RESUME, ON_PAUSE, ON_STOP, ON_DESTROY, ON_ANY }; enum class State { DESTROYED, INITIALIZED, CREATED, STARTED, RESUMED; fun isAtLeast(s: State) = true }
  abstract val currentState: State; abstract fun addObserver(o: LifecycleObserver); abstract fun removeObserver(o: LifecycleObserver) }
interface LifecycleOwner { val lifecycle: Lifecycle }
fun interface LifecycleEventObserver : LifecycleObserver { fun onStateChanged(source: LifecycleOwner, event: Lifecycle.Event) }
