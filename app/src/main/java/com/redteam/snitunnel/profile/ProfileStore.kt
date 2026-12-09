package com.redteam.snitunnel.profile

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** حالة بروفايلات السيرفرات المشتركة بين الشاشات، بتتزامن مع ملف JSON على القرص. */
class ProfileStore(context: Context) {
    private val repo = ProfileRepository(context)
    private val appCtx = context.applicationContext

    private val _profiles = MutableStateFlow(repo.loadAll())
    val profiles: StateFlow<List<ServerProfile>> = _profiles

    private val _activeId = MutableStateFlow(repo.getActiveId(appCtx))
    val activeId: StateFlow<String?> = _activeId

    val active: ServerProfile?
        get() = _profiles.value.firstOrNull { it.id == _activeId.value } ?: _profiles.value.firstOrNull()

    fun upsert(profile: ServerProfile) {
        repo.upsert(profile)
        _profiles.value = repo.loadAll()
        if (_activeId.value == null) setActive(profile.id)
    }

    fun delete(id: String) {
        repo.delete(id)
        _profiles.value = repo.loadAll()
        if (_activeId.value == id) _profiles.value.firstOrNull()?.let { setActive(it.id) }
    }

    fun setActive(id: String) {
        repo.setActiveId(appCtx, id)
        _activeId.value = id
    }

    fun get(id: String): ServerProfile? = _profiles.value.firstOrNull { it.id == id }

    companion object {
        @Volatile private var instance: ProfileStore? = null
        fun get(context: Context): ProfileStore =
            instance ?: synchronized(this) {
                instance ?: ProfileStore(context.applicationContext).also { instance = it }
            }
    }
}
