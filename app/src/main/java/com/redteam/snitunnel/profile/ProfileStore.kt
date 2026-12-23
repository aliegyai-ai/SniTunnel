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

    /**
     * 2.99.54 «ثبّت» (problems.md #110): الطريقة المثبّتة، أو null = تلقائي. المثبّتة هي **نفسها** النشطة دايماً: [setActive] من
     * المستخدم بينقل التثبيت معاه، و[suggestActive] من التطبيق مابيعملش حاجة وفيه تثبيت.
     */
    private val _pinnedId = MutableStateFlow(repo.getPinnedId(appCtx)?.takeIf { id -> _profiles.value.any { it.id == id } })
    val pinnedId: StateFlow<String?> = _pinnedId
    val pinned: ServerProfile? get() = _pinnedId.value?.let { get(it) }

    init { _pinnedId.value?.let { if (_activeId.value != it) setActive(it) } }

    /** null = رجوع للتلقائي (الطريقة النشطة بتفضل زي ما هي) */
    fun pin(id: String?) {
        if (id != null && get(id) == null) return
        repo.setPinnedId(appCtx, id)
        _pinnedId.value = id
        if (id != null) setActive(id)
    }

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
        if (_pinnedId.value == id) pin(null)
        if (_activeId.value == id) _profiles.value.firstOrNull()?.let { setActive(it.id) }
    }

    /** اختيار **المستخدم** (لو فيه تثبيت بيتنقل معاه). التطبيق لوحده؟ [suggestActive] */
    fun setActive(id: String) {
        repo.setActiveId(appCtx, id)
        _activeId.value = id
        if (_pinnedId.value != null && _pinnedId.value != id) { repo.setPinnedId(appCtx, id); _pinnedId.value = id }
    }

    /** التطبيق اختار طريقة لوحده ← مابتتغيّرش لو المستخدم مثبّت طريقة */
    fun suggestActive(id: String) { if (_pinnedId.value == null) setActive(id) }

    fun get(id: String): ServerProfile? = _profiles.value.firstOrNull { it.id == id }

    companion object {
        @Volatile private var instance: ProfileStore? = null
        fun get(context: Context): ProfileStore =
            instance ?: synchronized(this) {
                instance ?: ProfileStore(context.applicationContext).also { instance = it }
            }
    }
}
