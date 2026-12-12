package com.redteam.snitunnel.ui.screens

import androidx.compose.runtime.Composable
import com.redteam.snitunnel.profile.ServerProfile
import com.redteam.snitunnel.ui.screens.workshop.WorkshopDialog

/**
 * المعمل القديم اتستبدل بورشة البايلود (Repeater · Intruder · التطوير · السجل · المكتبة).
 * الاسم ده فاضل عشان تعديل السيرفر والمختبر بيفتحوه زي ما هما.
 */
@Composable
fun PayloadLabDialog(
    profile: ServerProfile,
    library: Map<String, String>,
    working: List<String>,
    onApply: (ServerProfile) -> Unit,
    onLibraryChanged: () -> Unit,
    onDismiss: () -> Unit
) = WorkshopDialog(profile, library, working, onApply, onLibraryChanged, onDismiss)
