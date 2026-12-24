package androidx.compose.ui.text.font
fun Font(resId: Int, weight: FontWeight = FontWeight.Normal): Font = androidx.compose.ui.text.platform.Font(java.io.File(System.getenv("LAB_REPO") + "/app/src/main/res/font/" + com.redteam.snitunnel.R.font.names[resId] + ".ttf"), weight)
