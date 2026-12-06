package br.com.mapp.finance

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Point
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import br.com.mapp.core.receipt.Receipt
import br.com.mapp.core.receipt.ReceiptLine
import br.com.mapp.core.receipt.ReceiptReader
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.atan2
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * **Foto da nota fiscal** (Financeiro → Lançar → Gasto → 📷 Foto da nota / Galeria). A câmera grava a foto
 * numa pasta do cache do app ([newPhotoUri]), o texto é reconhecido **no aparelho** (ML Kit com o modelo
 * embutido, o mesmo do leitor de ofertas) e a foto da câmera é apagada logo depois ([clear]); a da galeria
 * só é lida. Nada sai do celular. Quem entende a nota é o `core/receipt/ReceiptReader`.
 */
object ReceiptScanner {

    private const val DIR = "receipt"
    /**
     * Lado maior da foto lida: letra pequena da nota térmica com detalhe (12 MP da câmera quase inteiros); sem
     * memória, tenta de novo com [SMALL_SIDE].
     */
    private const val MAX_SIDE = 4000
    private const val SMALL_SIDE = 2400

    sealed class Result {
        class Ok(val receipt: Receipt) : Result()
        class Failed(val reason: String) : Result()
    }

    /** Autoridade do FileProvider da foto (manifest: `${applicationId}.receipts`). */
    fun authority(context: Context): String = context.packageName + ".receipts"

    /** Arquivo novo para a câmera gravar a foto; apaga foto que tenha sobrado de antes. */
    fun newPhotoUri(context: Context): Uri {
        val dir = File(context.cacheDir, DIR)
        dir.deleteRecursively()
        dir.mkdirs()
        val file = File(dir, "nota-${System.currentTimeMillis()}.jpg")
        return FileProvider.getUriForFile(context, authority(context), file)
    }

    /** Apaga as fotos da câmera. */
    fun clear(context: Context) {
        File(context.cacheDir, DIR).deleteRecursively()
    }

    /** Lê a nota da foto em [uri] (câmera ou galeria). */
    suspend fun read(context: Context, uri: Uri): Result = withContext(Dispatchers.Default) {
        val (image, bitmap) = try {
            try {
                load(context, uri, MAX_SIDE)
            } catch (e: OutOfMemoryError) {
                load(context, uri, SMALL_SIDE)
            }
        } catch (e: Exception) {
            return@withContext Result.Failed("Não consegui abrir a foto")
        } catch (e: OutOfMemoryError) {
            return@withContext Result.Failed("A foto é grande demais para este celular")
        }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            Result.Ok(ReceiptReader.read(lines(recognize(recognizer, image))))
        } catch (e: Exception) {
            Result.Failed("O reconhecimento do texto falhou (${e.message ?: e.javaClass.simpleName})")
        } finally {
            recognizer.close()
            bitmap?.recycle()
        }
    }

    /** Android 9+: reduz a foto para [maxSide] e já vem de pé (EXIF); antes do 9 o ML Kit lê o arquivo. */
    private fun load(context: Context, uri: Uri, maxSide: Int): Pair<InputImage, Bitmap?> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val longest = maxOf(w, h)
                if (longest > maxSide) {
                    val scale = maxSide.toDouble() / longest
                    decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
                }
            }
            return InputImage.fromBitmap(bitmap, 0) to bitmap
        }
        return InputImage.fromFilePath(context, uri) to null
    }

    private suspend fun recognize(recognizer: TextRecognizer, image: InputImage): Text =
        suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resumeWithException(it) }
        }

    private fun lines(text: Text): List<ReceiptLine> =
        text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
            val box = line.boundingBox ?: return@mapNotNull null
            ReceiptLine(line.text, box.left, box.top, box.right, box.bottom, angleOf(line.cornerPoints))
        }

    /** Inclinação da linha pelos cantos de cima (esquerdo → direito), em graus; positivo = desce para a direita. */
    private fun angleOf(points: Array<out Point>?): Float {
        if (points == null || points.size < 2) return 0f
        val a = points[0]
        val b = points[1]
        return Math.toDegrees(atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())).toFloat()
    }
}
