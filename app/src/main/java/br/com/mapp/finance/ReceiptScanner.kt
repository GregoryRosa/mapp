package br.com.mapp.finance

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Point
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import br.com.mapp.core.receipt.NfceQr
import br.com.mapp.core.receipt.NfceQrs
import br.com.mapp.core.receipt.Receipt
import br.com.mapp.core.receipt.ReceiptLine
import br.com.mapp.core.receipt.ReceiptReader
import com.google.mlkit.vision.barcode.BarcodeScanner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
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
 * numa pasta do cache do app ([newPhotoUri]), o texto e o QR Code são lidos **no aparelho** (ML Kit com os
 * modelos embutidos) e a foto da câmera é apagada logo depois ([clear]); a da galeria só é lida. A foto nunca
 * sai do celular; com a consulta ligada, só o link do QR Code vai para a SEFAZ do estado ([SefazFetcher]).
 * Quem entende a nota é o `core/receipt/ReceiptReader` (foto) e o `NfcePages` (página da SEFAZ).
 */
object ReceiptScanner {

    private const val DIR = "receipt"
    /**
     * Lado maior da foto lida: letra pequena da nota térmica com detalhe (12 MP da câmera quase inteiros); sem
     * memória, tenta de novo com [SMALL_SIDE].
     */
    private const val MAX_SIDE = 4000
    private const val SMALL_SIDE = 2400

    /** O que aconteceu com o QR Code da nota. */
    sealed class Lookup {
        /** QR Code não achado na foto (ou não é de nota fiscal). */
        object NoQr : Lookup()

        /** Consulta na SEFAZ desligada: só o valor do QR (nota em contingência) foi usado. */
        class Off(val qr: NfceQr) : Lookup()

        /** Nota lida da SEFAZ: valores exatos. */
        class Found(val qr: NfceQr) : Lookup()

        class Failed(val qr: NfceQr, val reason: String) : Lookup()
    }

    sealed class Result {
        class Ok(val receipt: Receipt, val lookup: Lookup = Lookup.NoQr) : Result()
        class Failed(val reason: String) : Result()
    }

    private const val PREFS = "mapp_receipt"
    private const val KEY_SEFAZ = "sefaz"

    /** Consultar a nota na SEFAZ pelo QR Code (padrão ligado; a chave fica no diálogo de lançamento). */
    fun sefazOn(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SEFAZ, true)

    fun setSefazOn(context: Context, on: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SEFAZ, on).apply()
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

    /**
     * Lê a nota da foto em [uri] (câmera ou galeria): texto (ML Kit) e **QR Code** da mesma foto, no aparelho.
     * Com o QR e [sefaz] ligado, abre a consulta da nota na SEFAZ ([SefazFetcher]: direta, mais uma tentativa e,
     * se a SEFAZ cortar a conexão, pelo navegador invisível) e usa os valores exatos de lá;
     * sem a SEFAZ, a foto (com o total do QR, se ele trouxer). [onStage] = o que está fazendo, para a tela.
     */
    suspend fun read(context: Context, uri: Uri, sefaz: Boolean, onStage: (String) -> Unit = {}): Result =
        withContext(Dispatchers.Default) {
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
            val scanner = BarcodeScanning.getClient(
                BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build(),
            )
            val lines: List<ReceiptLine>
            val qr: NfceQr?
            try {
                qr = scanQr(scanner, image)
                lines = try {
                    lines(recognize(recognizer, image))
                } catch (e: Exception) {
                    if (qr == null) {
                        return@withContext Result.Failed("O reconhecimento do texto falhou (${e.message ?: e.javaClass.simpleName})")
                    }
                    emptyList()
                }
            } finally {
                recognizer.close()
                scanner.close()
                bitmap?.recycle()
            }
            val photo = ReceiptReader.read(lines, knownTotal = qr?.value)
            when {
                qr == null -> Result.Ok(photo, Lookup.NoQr)
                !sefaz -> Result.Ok(photo, Lookup.Off(qr))
                else -> {
                    withContext(Dispatchers.Main) { onStage("Consultando a nota na SEFAZ…") }
                    when (val found = SefazFetcher.fetch(context, qr, onStage)) {
                        is SefazFetcher.Outcome.Found -> Result.Ok(ReceiptReader.fromSefaz(found.page, photo), Lookup.Found(qr))
                        is SefazFetcher.Outcome.Failed -> Result.Ok(photo, Lookup.Failed(qr, found.reason))
                    }
                }
            }
        }

    /** QR Code de nota fiscal na foto (o primeiro que for), ou null. */
    private suspend fun scanQr(scanner: BarcodeScanner, image: InputImage): NfceQr? =
        suspendCancellableCoroutine { cont ->
            scanner.process(image)
                .addOnSuccessListener { codes -> cont.resume(codes.firstNotNullOfOrNull { c -> c.rawValue?.let(NfceQrs::parse) }) }
                .addOnFailureListener { cont.resume(null) }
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
