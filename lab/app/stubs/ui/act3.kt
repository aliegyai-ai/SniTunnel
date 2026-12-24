package androidx.activity.result.contract
import android.net.Uri
import android.content.Intent
abstract class ActivityResultContract<I, O>
class ActivityResult(val resultCode: Int, val data: Intent?)
class ActivityResultContracts {
  class StartActivityForResult : ActivityResultContract<Intent, ActivityResult>()
  class RequestPermission : ActivityResultContract<String, Boolean>()
  class RequestMultiplePermissions : ActivityResultContract<Array<String>, Map<String, Boolean>>()
  class GetContent : ActivityResultContract<String, Uri?>()
  class OpenDocument : ActivityResultContract<Array<String>, Uri?>()
  class CreateDocument(m: String) : ActivityResultContract<String, Uri?>()
}
