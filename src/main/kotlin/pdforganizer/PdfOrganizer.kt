package pdforganizer

import com.formdev.flatlaf.extras.FlatSVGIcon
import com.formdev.flatlaf.ui.FlatUIUtils
import com.formdev.flatlaf.util.SystemFileChooser
import com.formdev.flatlaf.util.SystemFileChooser.FileNameExtensionFilter
import net.miginfocom.swing.MigLayout
import org.apache.pdfbox.Loader
import org.apache.pdfbox.cos.COSArray
import org.apache.pdfbox.cos.COSBase
import org.apache.pdfbox.cos.COSDictionary
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.cos.COSNull
import org.apache.pdfbox.cos.COSObject
import org.apache.pdfbox.cos.COSStream
import org.apache.pdfbox.cos.COSString
import org.apache.pdfbox.io.IOUtils
import org.apache.pdfbox.pdfwriter.compress.CompressParameters
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.pdmodel.interactive.action.PDActionGoTo
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDNamedDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageDestination
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem
import org.apache.pdfbox.pdmodel.interactive.form.PDAcroForm
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.rendering.RenderDestination
import java.awt.*
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.awt.dnd.DropTargetEvent
import java.awt.event.*
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.Path2D
import java.awt.geom.Rectangle2D
import java.awt.geom.RoundRectangle2D
import java.awt.image.BufferedImage
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.time.Instant
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import javax.imageio.ImageIO
import javax.swing.*
import javax.swing.border.MatteBorder
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.event.MenuDragMouseEvent
import javax.swing.text.JTextComponent
import kotlin.concurrent.withLock
import kotlin.math.*

private const val HEADER_WIDTH = 248
private const val STRIP_PADDING = 14
private const val CELL_GAP = 20
private const val GRID_ROW_GAP = 10
private const val LABEL_HEIGHT = 24
private const val PAPER_INSET = 4
private const val ROW_GAP = 12
private const val MIN_ZOOM = 90
private const val MAX_ZOOM = 360
private const val DEFAULT_ZOOM = 168
private const val PARTING_OFFSET = 12f
private const val POSITION_TAU_MS = 55f
private const val DRAG_THRESHOLD = 5
private const val SMALL_CACHE_BYTES = 160L * 1024 * 1024
private const val LARGE_CACHE_ENTRIES = 6
private const val RENDER_WORKERS = 3
private const val IMAGE_PAGE_LONG_SIDE = 842f
private const val DEFAULT_PHOTO_MARGIN_MM = 10f
private const val MAX_PHOTO_MARGIN_MM = 100f
private const val EMPTY_CARD = "empty"
private const val LIST_CARD = "list"
private val supportedExtensions = setOf("pdf", "png", "jpg", "jpeg")

private object OrganizerColors {
	private val panel: Color get() = UIManager.getColor("Panel.background") ?: Color(0xF2F2F2)
	val accent: Color get() = UIManager.getColor("Component.accentColor") ?: UIManager.getColor("Component.focusColor") ?: Color(0x2675BF)
	val workspace: Color get() = blendColors(panel, Color.BLACK, 0.03f)
	val card: Color get() = UIManager.getColor("List.background") ?: Color.WHITE
	val cardBorder: Color get() = blendColors(panel, UIManager.getColor("Component.borderColor") ?: Color.GRAY, 0.55f)
	val text: Color get() = UIManager.getColor("Label.foreground") ?: Color.BLACK
	val secondaryText: Color get() = UIManager.getColor("Label.disabledForeground") ?: Color.GRAY
	val error: Color get() = UIManager.getColor("Component.error.focusedBorderColor") ?: Color(0xD0, 0x3B, 0x3B)
	val danger = Color(0xE5, 0x48, 0x4D)
	val skeleton = Color(0xE9, 0xEC, 0xF0)
	val sourcePalette = listOf(
		Color(0x3B82F6),
		Color(0xF97316),
		Color(0x10B981),
		Color(0xA855F7),
		Color(0xEC4899),
		Color(0x14B8A6),
		Color(0xEAB308),
		Color(0xEF4444),
		Color(0x6366F1),
		Color(0x84CC16),
	)
}

private fun Color.withAlpha(alpha: Float): Color = Color(red, green, blue, (alpha.coerceIn(0f, 1f) * alpha().coerceAtLeast(0) / 255f * 255).roundToInt())

private fun Color.alpha(): Int = getAlpha()

private fun Color.toHex(): String = "#%02x%02x%02x".format(red, green, blue)

private fun approach(value: Float, target: Float, factor: Float, epsilon: Float = 0.35f): Float =
	if (abs(target - value) <= epsilon) target else value + (target - value) * factor

private fun svgIcon(path: String, size: Int = 16, color: Color? = null): FlatSVGIcon =
	FlatSVGIcon(path, size, size).also { icon ->
		if (color != null)
			icon.colorFilter = FlatSVGIcon.ColorFilter { color }
	}

// ---------------------------------------------------------------- Model

private data class PageSize(val width: Float, val height: Float) {
	fun rotated(rotation: Int): PageSize = if (Math.floorMod(rotation, 180) == 90) PageSize(height, width) else this

	val formatName: String
		get() {
			val shortSide = min(width, height) / 72f * 25.4f
			val longSide = max(width, height) / 72f * 25.4f
			return knownFormats.firstOrNull { (_, size) -> abs(size.first - shortSide) <= 3f && abs(size.second - longSide) <= 3f }?.first
				?: "${shortSide.roundToInt()}×${longSide.roundToInt()}"
		}

	val description: String
		get() {
			val widthMm = (width / 72f * 25.4f).roundToInt()
			val heightMm = (height / 72f * 25.4f).roundToInt()
			return if (knownFormats.any { it.first == formatName }) "$formatName · $widthMm × $heightMm mm" else "$widthMm × $heightMm mm"
		}

	companion object {
		private val knownFormats = listOf(
			"A0" to (841f to 1189f),
			"A1" to (594f to 841f),
			"A2" to (420f to 594f),
			"A3" to (297f to 420f),
			"A4" to (210f to 297f),
			"A5" to (148f to 210f),
			"A6" to (105f to 148f),
			"Carta" to (215.9f to 279.4f),
			"Legal" to (215.9f to 355.6f),
		)
	}
}

private enum class OrganizerSourceKind { PDF, IMAGE, BLANK }

private class OrganizerSource(
	val id: Int,
	val kind: OrganizerSourceKind,
	val originalFile: File?,
	val workingCopy: File?,
	val document: PDDocument?,
	val pageSizes: List<PageSize>,
	val color: Color,
) {
	val lock = ReentrantLock()
	val renderer: PDFRenderer? = document?.let(::PDFRenderer)
	val displayName: String get() = originalFile?.name ?: "Página en blanco"
}

private data class OrganizerPage(
	val id: Long,
	val source: OrganizerSource,
	val pageIndex: Int,
	val rotation: Int = 0,
	val photoMarginMm: Float = DEFAULT_PHOTO_MARGIN_MM,
) {
	val size: PageSize
		get() {
			val sourceSize = source.pageSizes[pageIndex]
			if (source.kind != OrganizerSourceKind.IMAGE) return sourceSize
			val paper = PageSize(PDRectangle.A4.width, PDRectangle.A4.height)
			return if (sourceSize.width > sourceSize.height) paper.rotated(90) else paper
		}

	/** The same centered, uncropped photo bounds for the preview and the PDF, in page points. */
	fun photoBounds(): Rectangle2D.Float {
		require(photoMarginMm in 0f..MAX_PHOTO_MARGIN_MM)
		val paper = size
		val photo = source.pageSizes[pageIndex]
		val margin = photoMarginMm * 72f / 25.4f
		val scale = min((paper.width - 2 * margin) / photo.width, (paper.height - 2 * margin) / photo.height)
		val width = photo.width * scale
		val height = photo.height * scale
		return Rectangle2D.Float((paper.width - width) / 2, (paper.height - height) / 2, width, height)
	}
}

private data class OrganizerDocument(val id: Long, val pages: List<OrganizerPage>)

private sealed interface DragPayload {
	class Pages(val pageIds: List<Long>) : DragPayload
	class Document(val documentId: Long, val snapshot: BufferedImage, val grabOffset: Point) : DragPayload
	object Files : DragPayload
}

private sealed interface DropSpot {
	data class IntoDocument(val documentId: Long, val index: Int) : DropSpot
	data class NewDocument(val position: Int) : DropSpot
}

private class ActiveDrag(val payload: DragPayload, var screenPoint: Point) {
	var spot: DropSpot? = null
	var pickup = 0f
}

private class ExportJob(val documentId: Long, val pages: List<OrganizerPage>, val title: String, val target: File)

private fun COSBase.dereferenced(): COSBase? = if (this is COSObject) `object` else this

/**
 * The export does not copy the name tables of the source, so links that use a name stop working.
 * This writes the page of each name into the link. LaTeX and Word make links like these.
 */
private fun resolveNamedDestinations(page: PDPage, source: PDDocument) {
	fun resolve(holder: COSDictionary, key: COSName) {
		val named = runCatching { PDDestination.create(holder.getDictionaryObject(key)) }.getOrNull() as? PDNamedDestination ?: return
		val resolved = runCatching { source.documentCatalog.findNamedDestinationPage(named) }.getOrNull() ?: return
		holder.setItem(key, COSArray().apply { resolved.cosObject.forEach(::add) })
	}

	for (annotation in page.annotations.map { it.cosObject }) {
		resolve(annotation, COSName.DEST)
		annotation.getCOSDictionary(COSName.A)?.takeIf { it.getNameAsString(COSName.S) == "GoTo" }?.let { resolve(it, COSName.D) }
	}
}

/** The field keys of a widget that is also its field. The others belong to the widget. */
private val fieldKeys = listOf("FT", "T", "TU", "TM", "Ff", "V", "DV", "DA", "Q", "DS", "RV", "Opt", "TI", "I", "MaxLen", "Lock", "SV", "Parent").map(COSName::getPDFName)

/** The additional actions of a field: keystroke, format, validate and calculate. The others belong to the widget. */
private val fieldActionKeys = listOf("K", "F", "V", "C").map(COSName::getPDFName)

/**
 * importPage() copies the page dictionary, but the annotations stay shared. When a page appears again, it gets its own annotations,
 * because an annotation belongs to one page. A copied form widget joins the field of the original, so both pages show the same value.
 */
private fun copyAnnotationsOfRepeatedPage(page: PDPage, source: PDDocument) {
	val annotations = page.cosObject.getCOSArray(COSName.ANNOTS) ?: return
	val copyOf = IdentityHashMap<COSDictionary, COSDictionary>()
	annotations.mapNotNull { it.dereferenced() as? COSDictionary }.forEach { copyOf[it] = COSDictionary(it) }
	for ((original, copy) in copyOf) {
		if (copy.containsKey(COSName.P)) copy.setItem(COSName.P, page)
		// Popups and replies point to the copies on this page.
		for (key in listOf(COSName.POPUP, COSName.IRT, COSName.PARENT))
			(copy.getDictionaryObject(key) as? COSDictionary)?.let(copyOf::get)?.let { copy.setItem(key, it) }
		if (copy.getCOSName(COSName.SUBTYPE) == COSName.WIDGET)
			addWidgetToField(original, copy, source)
	}
	page.cosObject.setItem(COSName.ANNOTS, COSArray().apply { annotations.forEach { add((it.dereferenced() as? COSDictionary)?.let(copyOf::get) ?: it) } })
}

private fun addWidgetToField(original: COSDictionary, copy: COSDictionary, source: PDDocument) {
	if (!original.containsKey(COSName.T)) {
		// The original is a kid of its field.
		(original.getDictionaryObject(COSName.PARENT) as? COSDictionary)?.getCOSArray(COSName.KIDS)?.add(copy)
		return
	}
	// The original is also its field. It becomes a field with two widgets.
	val field = COSDictionary()
	for (key in fieldKeys) {
		original.getItem(key)?.let { field.setItem(key, it) }
		original.removeItem(key)
		copy.removeItem(key)
	}
	original.getCOSDictionary(COSName.AA)?.let { actions ->
		val fieldActions = COSDictionary().apply { fieldActionKeys.forEach { key -> actions.getItem(key)?.let { setItem(key, it) } } }
		val widgetActions = COSDictionary(actions).apply { fieldActionKeys.forEach(::removeItem) }
		if (fieldActions.size() > 0) field.setItem(COSName.AA, fieldActions)
		for (widget in listOf(original, copy))
			if (widgetActions.size() > 0) widget.setItem(COSName.AA, widgetActions) else widget.removeItem(COSName.AA)
	}
	val siblings = (field.getDictionaryObject(COSName.PARENT) as? COSDictionary)?.getCOSArray(COSName.KIDS)
		?: source.documentCatalog.getAcroForm(null)?.cosObject?.getCOSArray(COSName.FIELDS)
	val calculationOrder = source.documentCatalog.getAcroForm(null)?.cosObject?.getCOSArray(COSName.CO)
	for (array in listOfNotNull(siblings, calculationOrder))
		(0 until array.size()).firstOrNull { array.getObject(it) === original }?.let { array.set(it, field) }
	field.setItem(COSName.KIDS, COSArray().apply { add(original); add(copy) })
	original.setItem(COSName.PARENT, field)
	copy.setItem(COSName.PARENT, field)
}

/**
 * importPage() keeps the widgets of the form fields, but the fields are in the AcroForm of the source.
 * This copies the fields that have widgets on the output pages. Field names that repeat across sources get a number.
 * Each field keeps the default appearance of its form, and fonts with a name that another form uses get a new name.
 */
private fun copyFormFields(output: PDDocument, sources: Collection<PDDocument>) {
	val outputWidgets = output.pages.flatMap { page -> page.annotations.map { it.cosObject } }.toSet()
	// The fields and widgets of the current source that stay in the output.
	val keptFieldDictionaries = HashSet<COSDictionary>()

	// Removes the widgets on other pages from the field tree. False when no widget stays.
	fun keepOutputWidgets(field: COSBase): Boolean {
		val dictionary = field.dereferenced() as? COSDictionary ?: return false
		val kids = dictionary.getCOSArray(COSName.KIDS)
		val kept = if (kids == null) {
			dictionary in outputWidgets
		} else {
			val keptKids = kids.filter(::keepOutputWidgets)
			dictionary.setItem(COSName.KIDS, COSArray().apply { keptKids.forEach(::add) })
			keptKids.isNotEmpty()
		}
		if (kept) keptFieldDictionaries += dictionary
		return kept
	}

	fun renameFonts(field: COSDictionary, newNames: Map<String, String>) {
		field.getString(COSName.DA)?.let { appearance ->
			field.setString(COSName.DA, Regex("""/([^\s/\[\]()<>{}%]+)""").replace(appearance) { match -> newNames[match.groupValues[1]]?.let { "/$it" } ?: match.value })
		}
		field.getCOSArray(COSName.KIDS)?.forEach { kid -> (kid.dereferenced() as? COSDictionary)?.let { renameFonts(it, newNames) } }
	}

	var form: PDAcroForm? = null
	val fields = COSArray()
	// The fields that calculate, in order. Viewers don't calculate the fields that are not in this list.
	val calculationOrder = COSArray()
	val fieldNames = HashSet<String>()
	val defaultResources = COSDictionary()
	for (source in sources) {
		val sourceForm = source.documentCatalog.getAcroForm(null) ?: continue
		keptFieldDictionaries.clear()
		val keptFields = sourceForm.cosObject.getCOSArray(COSName.FIELDS)?.filter(::keepOutputWidgets).orEmpty()
		if (keptFields.isEmpty()) continue
		val outputForm = form ?: PDAcroForm(output).also { form = it }
		val newFontNames = HashMap<String, String>()
		val newFieldNames = HashMap<String, String>()
		sourceForm.cosObject.getCOSDictionary(COSName.DR)?.let { sourceResources ->
			for ((type, entries) in sourceResources.entrySet()) {
				val sourceEntries = entries.dereferenced() as? COSDictionary ?: continue
				val outputEntries = defaultResources.getCOSDictionary(type) ?: COSDictionary().also { defaultResources.setItem(type, it) }
				for ((name, value) in sourceEntries.entrySet()) {
					val existing = outputEntries.getDictionaryObject(name)
					if (existing == null) {
						outputEntries.setItem(name, value)
					} else if (type == COSName.FONT && existing !== value.dereferenced()) {
						val newName = generateSequence(2) { it + 1 }.map { COSName.getPDFName("${name.name}_$it") }.first { !outputEntries.containsKey(it) }
						outputEntries.setItem(newName, value)
						newFontNames[name.name] = newName.name
					}
				}
			}
		}
		for (field in keptFields) {
			val dictionary = field.dereferenced() as COSDictionary
			dictionary.getString(COSName.T)?.let { name ->
				var uniqueName = name
				var counter = 2
				while (!fieldNames.add(uniqueName)) uniqueName = "${name}_${counter++}"
				if (uniqueName != name) {
					dictionary.setString(COSName.T, uniqueName)
					newFieldNames[name] = uniqueName
				}
			}
			if (!dictionary.containsKey(COSName.DA) && sourceForm.defaultAppearance.isNotEmpty())
				dictionary.setString(COSName.DA, sourceForm.defaultAppearance)
			if (newFontNames.isNotEmpty()) renameFonts(dictionary, newFontNames)
			fields.add(field)
		}
		if (newFieldNames.isNotEmpty()) renameFieldsInScripts(keptFieldDictionaries, newFieldNames)
		sourceForm.cosObject.getCOSArray(COSName.CO)?.filter { it.dereferenced() in keptFieldDictionaries }?.forEach(calculationOrder::add)
		if (sourceForm.needAppearances) outputForm.needAppearances = true
		if (outputForm.defaultAppearance.isEmpty()) outputForm.defaultAppearance = sourceForm.defaultAppearance
	}
	form?.let {
		it.cosObject.setItem(COSName.FIELDS, fields)
		if (defaultResources.size() > 0) it.cosObject.setItem(COSName.DR, defaultResources)
		if (calculationOrder.size() > 0) it.cosObject.setItem(COSName.CO, calculationOrder)
		output.documentCatalog.acroForm = it
	}
}

/**
 * Field scripts find other fields by name, like getField("Qty"). When a field gets a new name, this changes the name in the scripts of its form,
 * so Total_2 still calculates from Qty_2. Only getField() and the field list of AFSimple_Calculate() change, which is what Acrobat writes.
 * Other strings stay, because a field name can also be a value, like "Yes". Names that a script builds while it runs can't be found.
 */
private fun renameFieldsInScripts(fields: Collection<COSDictionary>, newNames: Map<String, String>) {
	// "Qty" and the names below it, like "Qty.unidades".
	fun renamed(name: String): String {
		val root = name.substringBefore('.')
		return newNames[root]?.let { it + name.substring(root.length) } ?: name
	}

	val quoted = Regex("""(["'])([^"'\\]*)\1""")
	fun renameQuoted(text: String) = quoted.replace(text) { match -> match.groupValues[1] + renamed(match.groupValues[2]) + match.groupValues[1] }

	// AFSimple_Calculate("SUM", new Array("Qty", "Price")), or with the fields in one string: AFSimple_Calculate("SUM", "Qty, Price").
	fun renameList(list: String): String {
		if (list.first() != '"' && list.first() != '\'') return renameQuoted(list)
		val names = list.substring(1, list.length - 1).split(",").joinToString(",") { part ->
			part.trim().takeIf { it.isNotEmpty() }?.let { part.replace(it, renamed(it)) } ?: part
		}
		return list.first() + names + list.last()
	}

	val getFieldCall = Regex("""(getField\s*\(\s*)(["'])([^"'\\]*)\2""")
	val simpleCalculation = Regex("""(AFSimple_Calculate\s*\(\s*(["'])\w+\2\s*,\s*)(new\s+Array\s*\([^)]*\)|\[[^\]]*]|"[^"]*"|'[^']*')""")
	fun renameReferences(script: String): String {
		val withCalls = getFieldCall.replace(script) { match ->
			val (call, quote, name) = match.destructured
			call + quote + renamed(name) + quote
		}
		return simpleCalculation.replace(withCalls) { match -> match.groupValues[1] + renameList(match.groupValues[3]) }
	}

	val visited = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())

	fun rewrite(action: COSBase?) {
		when (val value = action?.dereferenced()) {
			is COSArray -> value.forEach(::rewrite)
			is COSDictionary -> {
				if (!visited.add(value)) return
				if (value.getCOSName(COSName.S) == COSName.JAVA_SCRIPT) {
					val script = when (val js = value.getDictionaryObject(COSName.JS)) {
						is COSString -> js.string
						is COSStream -> js.toTextString()
						else -> null
					}
					if (script != null) {
						val renamed = renameReferences(script)
						if (renamed != script) value.setItem(COSName.JS, COSString(renamed))
					}
				}
				rewrite(value.getItem(COSName.NEXT))
			}
			else -> Unit
		}
	}

	for (field in fields) {
		rewrite(field.getItem(COSName.A))
		field.getCOSDictionary(COSName.AA)?.let { actions -> actions.keySet().forEach { rewrite(actions.getItem(it)) } }
	}
}

/** Field scripts can call functions that the document defines when it opens, in the JavaScript of the catalog. This copies them from each source. */
private fun copyDocumentJavaScript(output: PDDocument, sources: Collection<PDDocument>) {
	val scripts = sortedMapOf<String, COSBase>()
	fun collect(node: COSDictionary) {
		node.getCOSArray(COSName.NAMES)?.let { names ->
			for (index in 0 until names.size() - 1 step 2) {
				val name = (names.getObject(index) as? COSString)?.string ?: continue
				// The names only label the scripts, so a name that another source uses gets a number.
				var uniqueName = name
				var counter = 2
				while (uniqueName in scripts) uniqueName = "${name}_${counter++}"
				scripts[uniqueName] = names.get(index + 1)
			}
		}
		node.getCOSArray(COSName.KIDS)?.forEach { kid -> (kid.dereferenced() as? COSDictionary)?.let(::collect) }
	}

	for (source in sources)
		source.documentCatalog.cosObject.getCOSDictionary(COSName.NAMES)?.getCOSDictionary(COSName.JAVA_SCRIPT)?.let(::collect)
	if (scripts.isEmpty()) return
	val tree = COSDictionary().apply {
		setItem(COSName.NAMES, COSArray().apply { scripts.forEach { (name, script) -> add(COSString(name)); add(script) } })
	}
	output.documentCatalog.cosObject.setItem(COSName.NAMES, COSDictionary().apply { setItem(COSName.JAVA_SCRIPT, tree) })
}

/**
 * The bookmarks are in the catalog of the source. This copies the bookmarks that go to exported pages, and the bookmarks that contain them.
 * The bookmarks of each source follow the ones of the source before it.
 */
private fun copyBookmarks(output: PDDocument, sources: Collection<PDDocument>, outputPageOf: Map<COSDictionary, PDPage>) {
	val outline = PDDocumentOutline()
	val visited = Collections.newSetFromMap(IdentityHashMap<COSDictionary, Boolean>())

	// The destination on the output page, or null when the page is not exported.
	fun outputDestinationOf(item: PDOutlineItem, source: PDDocument): PDDestination? {
		val destination = runCatching { item.destination ?: (item.action as? PDActionGoTo)?.destination }.getOrNull()
		val pageDestination = when (destination) {
			is PDPageDestination -> destination
			is PDNamedDestination -> runCatching { source.documentCatalog.findNamedDestinationPage(destination) }.getOrNull()
			else -> null
		} ?: return null
		val page = (pageDestination.cosObject.getObject(0) as? COSDictionary)?.let(outputPageOf::get) ?: return null
		return PDDestination.create(COSArray().apply { pageDestination.cosObject.forEach(::add); set(0, page) })
	}

	fun copy(item: PDOutlineItem, source: PDDocument): PDOutlineItem? {
		if (!visited.add(item.cosObject)) return null
		val children = item.children().mapNotNull { copy(it, source) }
		val destination = outputDestinationOf(item, source)
		if (destination == null && children.isEmpty()) return null
		return PDOutlineItem().also { copied ->
			copied.title = item.title
			destination?.let { copied.destination = it }
			// The color and the style.
			for (key in listOf(COSName.C, COSName.F)) item.cosObject.getItem(key)?.let { copied.cosObject.setItem(key, it) }
			children.forEach(copied::addLast)
			if (item.isNodeOpen) copied.openNode()
		}
	}

	for (source in sources)
		source.documentCatalog.documentOutline?.children()?.forEach { item -> copy(item, source)?.let(outline::addLast) }
	if (outline.hasChildren()) {
		outline.openNode()
		output.documentCatalog.documentOutline = outline
	}
}

/**
 * The pages keep their layers, but the list of layers and the layers that are off are in the catalog of the source.
 * Without them, viewers show every layer, also the ones that are off in the source. This merges the default view of each source.
 */
private fun copyOptionalContent(output: PDDocument, sources: Collection<PDDocument>) {
	val radioGroupsKey = COSName.getPDFName("RBGroups")
	val lockedKey = COSName.getPDFName("Locked")
	val layers = COSArray()
	val view = COSDictionary()
	fun addAll(key: COSName, values: Iterable<COSBase>) {
		val array = view.getCOSArray(key) ?: COSArray().also { view.setItem(key, it) }
		values.forEach(array::add)
	}

	for (source in sources) {
		val properties = source.documentCatalog.cosObject.getCOSDictionary(COSName.OCPROPERTIES) ?: continue
		val sourceLayers = properties.getCOSArray(COSName.OCGS) ?: continue
		val sourceView = properties.getCOSDictionary(COSName.D) ?: COSDictionary()
		sourceLayers.forEach(layers::add)
		// The output view starts with every layer on, so a source that starts with every layer off lists the layers that it doesn't turn on.
		val on = sourceView.getCOSArray(COSName.ON)?.map { it.dereferenced() }.orEmpty()
		addAll(
			COSName.OFF,
			if (sourceView.getCOSName(COSName.BASE_STATE) == COSName.OFF) sourceLayers.filter { it.dereferenced() !in on } else sourceView.getCOSArray(COSName.OFF) ?: emptyList(),
		)
		addAll(COSName.ORDER, sourceView.getCOSArray(COSName.ORDER) ?: sourceLayers)
		for (key in listOf(radioGroupsKey, lockedKey, COSName.AS))
			sourceView.getCOSArray(key)?.let { addAll(key, it) }
		if (!view.containsKey(COSName.NAME)) sourceView.getItem(COSName.NAME)?.let { view.setItem(COSName.NAME, it) }
	}
	if (layers.size() == 0) return
	output.documentCatalog.cosObject.setItem(COSName.OCPROPERTIES, COSDictionary().apply {
		setItem(COSName.OCGS, layers)
		setItem(COSName.D, view)
	})
}

/**
 * importPage() keeps everything the source page refers to, and some of it refers to other source pages: /P of the annotations,
 * links, actions in /AA or /Next... save() writes everything it can reach, so the output would contain the full source file,
 * with the removed pages hidden inside. Run this last, just before save().
 */
private fun detachFromSourcePages(output: PDDocument, outputPageOf: Map<COSDictionary, PDPage>) {
	val outputPages = output.pages.map { it.cosObject }.toSet()
	val outputPageTree = output.pages.cosObject

	// A page or page tree node of a source document.
	fun sourcePageOf(value: COSBase?): COSDictionary? {
		val dictionary = value?.dereferenced() as? COSDictionary ?: return null
		val type = dictionary.getCOSName(COSName.TYPE)
		return dictionary.takeIf { type == COSName.PAGE && it !in outputPages || type == COSName.PAGES && it !== outputPageTree }
	}

	fun pointsToRemovedPage(holder: COSDictionary, key: COSName): Boolean =
		sourcePageOf((holder.getDictionaryObject(key) as? COSArray)?.firstOrNull())?.let { it !in outputPageOf } == true

	// Links to pages that are not in the output go away, instead of pointing to nothing.
	val outputAnnotations = output.pages.flatMap { page -> page.annotations.map { it.cosObject } }.toSet()
	for (page in output.pages) {
		page.cosObject.removeItem(COSName.B)
		for (annotation in page.annotations.map { it.cosObject }) {
			if (pointsToRemovedPage(annotation, COSName.DEST)) annotation.removeItem(COSName.DEST)
			val action = annotation.getCOSDictionary(COSName.A)
			if (action?.getNameAsString(COSName.S) == "GoTo" && pointsToRemovedPage(action, COSName.D)) annotation.removeItem(COSName.A)
			val linkedAnnotationKeys = if (annotation.getCOSName(COSName.SUBTYPE) == COSName.POPUP) listOf(COSName.PARENT) else listOf(COSName.POPUP, COSName.IRT)
			for (key in linkedAnnotationKeys) {
				if ((annotation.getDictionaryObject(key) as? COSDictionary)?.let { it !in outputAnnotations } == true)
					annotation.removeItem(key)
			}
		}
	}

	// Every other reference that save() can reach: an exported page points to its output page, and the other source pages go away.
	val visited = Collections.newSetFromMap(IdentityHashMap<COSBase, Boolean>())
	val pending = ArrayDeque<COSBase>().apply { add(output.documentCatalog.cosObject) }
	while (pending.isNotEmpty()) {
		val container = pending.removeLast().dereferenced()
		if (container == null || !visited.add(container)) continue
		fun visitOrDetach(value: COSBase?, replace: (PDPage) -> Unit, remove: () -> Unit) {
			val sourcePage = sourcePageOf(value)
			when {
				sourcePage == null -> if (value is COSObject || value is COSDictionary || value is COSArray) pending.add(value)
				sourcePage in outputPageOf -> replace(outputPageOf.getValue(sourcePage))
				else -> remove()
			}
		}
		when (container) {
			is COSDictionary -> for (key in container.keySet().toList()) {
				visitOrDetach(container.getItem(key), { container.setItem(key, it) }, { container.removeItem(key) })
			}
			is COSArray -> for (index in 0 until container.size()) {
				visitOrDetach(container.get(index), { container.set(index, it) }, { container.set(index, COSNull.NULL) })
			}
		}
	}
}

private const val WORK_DIRECTORY_PREFIX = "organizar_pdfs_"
private const val WORK_DIRECTORY_LOCK = ".lock"

/**
 * Each workspace keeps the copies of its files in a work folder, and locks a file in it while it is open.
 * A folder can stay behind: a PDF viewer still has a preview open, a file was still opening when the window closed, the app crashed...
 * This deletes the old folders that no workspace locks.
 */
private fun deleteLeftoverWorkDirectories(temporaryDirectory: Path) {
	val directories = runCatching { Files.newDirectoryStream(temporaryDirectory, "$WORK_DIRECTORY_PREFIX*").use { it.toList() } }.getOrDefault(emptyList())
	for (directory in directories) {
		val free = runCatching {
			// A workspace that starts right now may not have its lock yet. Folders without a lock file are from older versions, or the cleanup deleted it.
			val created = Files.readAttributes(directory, BasicFileAttributes::class.java).creationTime().toInstant()
			created < Instant.now().minusSeconds(60) &&
				FileChannel.open(directory.resolve(WORK_DIRECTORY_LOCK), StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel -> channel.tryLock()?.also { it.release() } != null }
		}.getOrDefault(false)
		if (free) deleteDirectory(directory)
	}
}

private fun deleteDirectory(directory: Path) {
	runCatching {
		Files.walk(directory).use { paths ->
			paths.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } }
		}
	}
}

// ---------------------------------------------------------------- Rendering

private data class PageImageKey(val source: OrganizerSource, val pageIndex: Int, val large: Boolean)

private class PageImage(val image: BufferedImage, val scale: Float) {
	val bytes: Long get() = image.width.toLong() * image.height * 4
}

private class PageRenderRequest(val key: PageImageKey, val scale: Float)

/** Lives on the EDT. Small images are the strip thumbnails, large ones are for the page viewer. */
private class PageImageCache {
	private val small = LinkedHashMap<PageImageKey, PageImage>(256, 0.75f, true)
	private val large = LinkedHashMap<PageImageKey, PageImage>(8, 0.75f, true)
	private var smallBytes = 0L
	private val arrivals = HashMap<PageImageKey, Long>()
	val failed = HashSet<PageImageKey>()

	operator fun get(key: PageImageKey): PageImage? = (if (key.large) large else small)[key]

	fun put(key: PageImageKey, image: PageImage) {
		if (key.large) {
			large[key] = image
			val iterator = large.entries.iterator()
			while (large.size > LARGE_CACHE_ENTRIES && iterator.hasNext()) {
				arrivals.remove(iterator.next().key)
				iterator.remove()
			}
		} else {
			small.put(key, image)?.let { smallBytes -= it.bytes }
			smallBytes += image.bytes
			val iterator = small.entries.iterator()
			while (smallBytes > SMALL_CACHE_BYTES && iterator.hasNext()) {
				val entry = iterator.next()
				smallBytes -= entry.value.bytes
				arrivals.remove(entry.key)
				iterator.remove()
			}
		}
		arrivals[key] = System.nanoTime()
	}

	fun fadeIn(key: PageImageKey): Float {
		val arrival = arrivals[key] ?: return 1f
		val elapsedMs = (System.nanoTime() - arrival) / 1_000_000f
		if (elapsedMs >= FADE_MS) {
			arrivals.remove(key)
			return 1f
		}
		return elapsedMs / FADE_MS
	}

	fun clear() {
		small.clear()
		large.clear()
		arrivals.clear()
		smallBytes = 0
	}

	companion object {
		const val FADE_MS = 200f
	}
}

/** Renders the pages that the EDT asks for. A new [submit] replaces the whole queue, so pages that scroll away are never rendered. */
private class PageRenderService(private val onRendered: (PageRenderRequest, BufferedImage?) -> Unit) {
	private val queueLock = ReentrantLock()
	private val queueChanged = queueLock.newCondition()
	private var queue = emptyList<PageRenderRequest>()
	private val inFlight = HashSet<PageImageKey>()

	@Volatile
	private var closed = false

	init {
		repeat(RENDER_WORKERS) { index ->
			Thread(::workLoop, "pdf-organizer-render-$index").apply {
				isDaemon = true
				priority = Thread.NORM_PRIORITY - 1
				start()
			}
		}
	}

	fun submit(requests: List<PageRenderRequest>) {
		queueLock.withLock {
			queue = requests.filter { it.key !in inFlight }
			queueChanged.signalAll()
		}
	}

	fun shutdown() {
		closed = true
		queueLock.withLock {
			queue = emptyList()
			queueChanged.signalAll()
		}
	}

	private fun workLoop() {
		while (true) {
			val request = queueLock.withLock {
				var next: PageRenderRequest? = null
				while (next == null) {
					if (closed) return
					// Each source renders on one thread at a time: PDFBox documents aren't thread-safe.
					next = queue.firstOrNull { it.key.source.lock.tryLock() }
					if (next == null) {
						if (queue.isEmpty())
							queueChanged.await()
						else
							queueChanged.await(40, TimeUnit.MILLISECONDS)
					}
				}
				queue = queue.filter { it !== next }
				inFlight.add(next.key)
				next
			}
			val image = try {
				if (closed) null else renderPageImage(request)
			} catch (_: Throwable) {
				null
			} finally {
				request.key.source.lock.unlock()
			}
			queueLock.withLock {
				inFlight.remove(request.key)
				queueChanged.signalAll()
			}
			if (!closed)
				SwingUtilities.invokeLater { onRendered(request, image) }
		}
	}
}

private fun renderPageImage(request: PageRenderRequest): BufferedImage? {
	val source = request.key.source
	return when (source.kind) {
		OrganizerSourceKind.PDF -> checkNotNull(source.renderer).let { renderer ->
			renderer.isSubsamplingAllowed = !request.key.large
			renderer.renderImage(request.key.pageIndex, request.scale.coerceAtMost(6f), ImageType.RGB, RenderDestination.VIEW)
		}
		OrganizerSourceKind.IMAGE -> {
			val size = source.pageSizes.single()
			readScaledImage(
				checkNotNull(source.workingCopy),
				ceil(size.width * request.scale).toInt(),
				ceil(size.height * request.scale).toInt(),
			)
		}
		OrganizerSourceKind.BLANK -> null
	}
}

private fun readImageDimensions(file: File): Pair<Int, Int>? {
	val input = ImageIO.createImageInputStream(file) ?: return null
	return input.use {
		val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return@use null
		try {
			reader.input = input
			reader.getWidth(0) to reader.getHeight(0)
		} finally {
			reader.dispose()
		}
	}
}

private fun readScaledImage(file: File, targetWidth: Int, targetHeight: Int): BufferedImage? {
	val input = ImageIO.createImageInputStream(file) ?: return null
	return input.use {
		val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return@use null
		try {
			reader.input = input
			val subsampling = max(1, min(reader.getWidth(0) / max(1, targetWidth * 2), reader.getHeight(0) / max(1, targetHeight * 2)))
			val parameters = reader.defaultReadParam.apply { setSourceSubsampling(subsampling, subsampling, 0, 0) }
			scaleImage(reader.read(0, parameters), targetWidth, targetHeight)
		} finally {
			reader.dispose()
		}
	}
}

private fun scaleImage(image: BufferedImage, width: Int, height: Int): BufferedImage {
	fun drawScaled(source: Image, targetWidth: Int, targetHeight: Int) =
		BufferedImage(max(1, targetWidth), max(1, targetHeight), BufferedImage.TYPE_INT_RGB).also { scaled ->
			val graphics = scaled.createGraphics()
			graphics.color = Color.WHITE
			graphics.fillRect(0, 0, scaled.width, scaled.height)
			graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
			graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
			graphics.drawImage(source, 0, 0, scaled.width, scaled.height, null)
			graphics.dispose()
		}

	var current = image
	while (current.width / 2 >= width && current.height / 2 >= height)
		current = drawScaled(current, current.width / 2, current.height / 2)
	return drawScaled(current, width, height)
}

/** Scale (pixels per point) that fits the page in the box in both orientations, so a rotation never needs a new render. */
private fun renderScaleToFit(size: PageSize, boxWidth: Float, boxHeight: Float): Float =
	max(min(boxWidth / size.width, boxHeight / size.height), min(boxWidth / size.height, boxHeight / size.width))

/** Axis-aligned bounds of a page rotated by [angleDegrees] and fitted in the box. */
private fun fittedPaperBounds(size: PageSize, angleDegrees: Float, centerX: Float, centerY: Float, boxWidth: Float, boxHeight: Float): Rectangle2D.Float {
	val radians = Math.toRadians(angleDegrees.toDouble())
	val cos = abs(cos(radians)).toFloat()
	val sin = abs(sin(radians)).toFloat()
	val boundsWidth = size.width * cos + size.height * sin
	val boundsHeight = size.width * sin + size.height * cos
	val fit = min(boxWidth / boundsWidth, boxHeight / boundsHeight)
	return Rectangle2D.Float(centerX - boundsWidth * fit / 2, centerY - boundsHeight * fit / 2, boundsWidth * fit, boundsHeight * fit)
}

/** Paints a sheet of paper with its page image. Returns its axis-aligned bounds. */
private fun paintPaper(
	graphics: Graphics2D,
	page: OrganizerPage,
	centerX: Float,
	centerY: Float,
	boxWidth: Float,
	boxHeight: Float,
	angleDegrees: Float,
	image: BufferedImage?,
	imageAlpha: Float,
	failed: Boolean,
	elevation: Float,
	selected: Boolean,
): Rectangle2D.Float {
	val size = page.size
	val bounds = fittedPaperBounds(size, angleDegrees, centerX, centerY, boxWidth, boxHeight)
	val radians = Math.toRadians(angleDegrees.toDouble())
	val cos = abs(cos(radians)).toFloat()
	val sin = abs(sin(radians)).toFloat()
	val fit = bounds.width / (size.width * cos + size.height * sin)
	val width = size.width * fit
	val height = size.height * fit

	val paper = graphics.create() as Graphics2D
	try {
		paper.translate(centerX.toDouble(), centerY.toDouble())
		paper.rotate(radians)
		for (layer in 3 downTo 1) {
			val spread = layer * (1f + elevation * 1.6f)
			paper.color = Color(0, 0, 0, ((0.035f + elevation * 0.03f) * (4 - layer) * 255 / 2).roundToInt().coerceIn(0, 255))
			paper.fill(
				RoundRectangle2D.Float(
					-width / 2 - spread,
					-height / 2 - spread + 1.5f + elevation * 3f,
					width + spread * 2,
					height + spread * 2,
					6f + spread * 2,
					6f + spread * 2,
				)
			)
		}
		val sheet = RoundRectangle2D.Float(-width / 2, -height / 2, width, height, 4f, 4f)
		paper.color = Color.WHITE
		paper.fill(sheet)
		when {
			image != null -> {
				val previousComposite = paper.composite
				if (imageAlpha < 1f)
					paper.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, imageAlpha.coerceIn(0f, 1f))
				val clip = paper.clip
				paper.clip(sheet)
				val imageBounds = if (page.source.kind == OrganizerSourceKind.IMAGE) page.photoBounds() else Rectangle2D.Float(0f, 0f, size.width, size.height)
				paper.drawImage(
					image,
					AffineTransform(
						imageBounds.width * fit / image.width,
						0f,
						0f,
						imageBounds.height * fit / image.height,
						-width / 2 + imageBounds.x * fit,
						-height / 2 + imageBounds.y * fit,
					),
					null,
				)
				paper.clip = clip
				paper.composite = previousComposite
			}
			failed -> {
				val icon = svgIcon("svg/balloonWarning.svg", 20)
				icon.paintIcon(null, paper, -10, -10)
			}
			page.source.kind != OrganizerSourceKind.BLANK -> {
				// Skeleton text lines while the page renders.
				paper.color = OrganizerColors.skeleton
				val margin = width * 0.14f
				val lineHeight = max(2f, height * 0.022f)
				var y = -height / 2 + height * 0.12f
				var line = 0
				while (y < height / 2 - height * 0.12f) {
					val lineWidth = (width - margin * 2) * (if (line % 5 == 4) 0.55f else if (line % 3 == 2) 0.82f else 1f)
					paper.fill(RoundRectangle2D.Float(-width / 2 + margin, y, lineWidth, lineHeight, lineHeight, lineHeight))
					y += lineHeight * 2.6f
					line++
				}
			}
		}
		paper.color = Color(0, 0, 0, 40)
		paper.stroke = BasicStroke(1f)
		paper.draw(sheet)
		if (selected) {
			paper.color = OrganizerColors.accent
			paper.stroke = BasicStroke(2.5f)
			paper.draw(RoundRectangle2D.Float(-width / 2 - 3.5f, -height / 2 - 3.5f, width + 7f, height + 7f, 9f, 9f))
		}
	} finally {
		paper.dispose()
	}
	return bounds
}

private fun paintCheckBadge(graphics: Graphics2D, centerX: Float, centerY: Float, diameter: Float) {
	graphics.color = OrganizerColors.accent
	graphics.fill(Ellipse2D.Float(centerX - diameter / 2, centerY - diameter / 2, diameter, diameter))
	graphics.color = Color.WHITE
	graphics.stroke = BasicStroke(diameter * 0.12f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
	graphics.draw(
		Path2D.Float().apply {
			moveTo(centerX - diameter * 0.22f, centerY + diameter * 0.01f)
			lineTo(centerX - diameter * 0.05f, centerY + diameter * 0.18f)
			lineTo(centerX + diameter * 0.24f, centerY - diameter * 0.16f)
		}
	)
}

private fun paintSpinner(graphics: Graphics2D, centerX: Float, centerY: Float, radius: Float, angle: Float, color: Color) {
	graphics.color = color
	graphics.stroke = BasicStroke(radius * 0.28f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
	graphics.draw(java.awt.geom.Arc2D.Float(centerX - radius, centerY - radius, radius * 2, radius * 2, -angle, 260f, java.awt.geom.Arc2D.OPEN))
}

private fun Graphics2D.enableQualityRendering() {
	setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
	setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
	setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
	setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
}

private class DotIcon(private val color: Color, private val diameter: Int = 8) : Icon {
	override fun getIconWidth() = diameter + 2

	override fun getIconHeight() = diameter + 2

	override fun paintIcon(component: Component?, graphics: Graphics, x: Int, y: Int) {
		val graphics2D = graphics.create() as Graphics2D
		try {
			graphics2D.enableQualityRendering()
			graphics2D.color = color
			graphics2D.fill(Ellipse2D.Float(x + 1f, y + 1f, diameter.toFloat(), diameter.toFloat()))
		} finally {
			graphics2D.dispose()
		}
	}
}

private class GripHandle : JComponent() {
	init {
		preferredSize = Dimension(10, 22)
		cursor = Cursor.getPredefinedCursor(Cursor.MOVE_CURSOR)
		toolTipText = "Arrastra para mover el documento"
	}

	override fun paintComponent(graphics: Graphics) {
		val graphics2D = graphics.create() as Graphics2D
		try {
			graphics2D.enableQualityRendering()
			graphics2D.color = OrganizerColors.secondaryText
			val top = (height - 14) / 2f
			for (row in 0..2) for (column in 0..1)
				graphics2D.fill(Ellipse2D.Float(1f + column * 5f, top + row * 5.5f, 3f, 3f))
		} finally {
			graphics2D.dispose()
		}
	}
}

private enum class StripPart { NONE, PAGE, PREVIEW, ROTATE_LEFT, ROTATE_RIGHT, DELETE, SPLIT, ADD }

private data class StripHit(val part: StripPart, val index: Int)

private class CellState(
	var x: Float,
	var y: Float,
	var alpha: Float,
	var scale: Float,
	var angle: Float,
	var targetAngle: Float,
	var delayMs: Float = 0f,
)

private enum class LightboxButton { PREVIOUS, NEXT, ROTATE_LEFT, ROTATE_RIGHT, DELETE, CLOSE }

// ---------------------------------------------------------------- Workspace

/**
 * Page organizer: one row per output document, one thumbnail per page. Pages move between rows by drag and drop,
 * and every row saves as its own PDF. It splits and joins PDFs with the same gestures.
 */
internal class PdfOrganizerWorkspace : JPanel(MigLayout("fill, insets 0, gap 0, wrap 1", "[grow, fill]", "[][grow, fill]")) {
	private val status = OrganizerStatusBar()
	val statusBar: JComponent get() = status

	private val workDirectory: Path = Files.createTempDirectory(WORK_DIRECTORY_PREFIX)
	private val workDirectoryLock = FileChannel.open(workDirectory.resolve(WORK_DIRECTORY_LOCK), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).also { it.lock() }
	private val sources = mutableListOf<OrganizerSource>()
	private val blankSource = OrganizerSource(
		id = 0,
		kind = OrganizerSourceKind.BLANK,
		originalFile = null,
		workingCopy = null,
		document = null,
		pageSizes = listOf(PageSize(PDRectangle.A4.width, PDRectangle.A4.height)),
		color = Color.GRAY,
	)
	private var nextSourceId = 1
	private var nextEntityId = 1L

	private var documents = emptyList<OrganizerDocument>()
	private val documentNames = HashMap<Long, String>()
	// The pages and the name of each document when it was last saved or opened.
	private val savedDocuments = HashMap<Long, Pair<List<OrganizerPage>, String>>()
	private val undoStack = ArrayDeque<List<OrganizerDocument>>()
	private val redoStack = ArrayDeque<List<OrganizerDocument>>()
	private val selection = LinkedHashSet<Long>()
	private var selectionAnchor: Long? = null

	/** The end of a Shift selection that moves. The other end is the anchor. */
	private var selectionFocus: Long? = null
	private var zoom = DEFAULT_ZOOM
	private var lastSaveDirectory: File? = null
	private var pendingLoads = 0
	private var released = false
	private var runningSaves = 0

	// Saves run one after another, so an older save can't replace the file of a newer one.
	private val saveExecutor = Executors.newSingleThreadExecutor { Thread(it, "pdf-organizer-save").apply { isDaemon = true } }

	private val imageCache = PageImageCache()
	private val renderService = PageRenderService(::onPageRendered)
	private var thumbnailRequestScheduled = false

	private val rowViews = LinkedHashMap<Long, DocumentRowView>()
	private val listPanel = DocumentListPanel()
	private val newDocumentZone = NewDocumentZone()
	private val emptyState = EmptyStatePanel()
	private val listScrollPane = object : JScrollPane(listPanel) {
		override fun processMouseWheelEvent(e: MouseWheelEvent) {
			if (e.isControlDown) {
				zoomBy(e.preciseWheelRotation)
				e.consume()
			} else {
				super.processMouseWheelEvent(e)
			}
		}
	}
	private val mainCards = CardLayout()
	private val mainArea = JPanel(mainCards)
	private val dragLayer = DragLayer()
	private var lightbox: PageLightbox? = null
	private var drag: ActiveDrag? = null
	private val frameTimer = Timer(15) { onFrame() }
	private var lastFrameNanos = 0L
	private var framesUntilNanos = 0L

	private val addFilesButton = toolbarButton("svg/addFile.svg", "Añadir PDFs o imágenes (Ctrl+O)", "Añadir archivos") { chooseFiles(null) }
	private val undoButton = toolbarButton("svg/undo.svg", "Deshacer (Ctrl+Z)") { undo() }
	private val redoButton = toolbarButton("svg/redo.svg", "Rehacer (Ctrl+Y)") { redo() }
	private val rotateLeftButton = toolbarButton("svg/rotateLeft.svg", "Girar la selección a la izquierda (Ctrl+Mayús+R)") { rotateSelection(-90) }
	private val rotateRightButton = toolbarButton("svg/rotateRight.svg", "Girar la selección a la derecha (Ctrl+R)") { rotateSelection(90) }
	private val duplicateButton = toolbarButton("svg/duplicate.svg", "Duplicar la selección (Ctrl+D)") { duplicateSelection() }
	private val extractButton = toolbarButton("svg/newDocument.svg", "Mover la selección a un documento nuevo") { extractSelection() }
	private val photoMarginButton = toolbarButton("svg/imageGutter.svg", "Margen de las fotos seleccionadas…", "Margen") { askPhotoMargin() }
	private val deleteButton = toolbarButton("svg/trash.svg", "Eliminar la selección (Supr)") { deleteSelection() }
	private val mergeAllButton = toolbarButton("svg/addList.svg", "Unir todos los documentos en uno", "Unir todos") { mergeAllDocuments() }
	private val saveAllButton = JButtonBlue("Guardar todos", svgIcon("svg/download.svg", 16, Color.WHITE)).apply {
		toolTipText = "Guardar cada documento como un PDF en una carpeta"
		isFocusable = false
		addActionListener { saveAllDocuments() }
	}
	private val zoomSlider = JSlider(MIN_ZOOM, MAX_ZOOM, DEFAULT_ZOOM).apply {
		toolTipText = "Tamaño de las miniaturas (Ctrl+rueda)"
		isFocusable = false
		addChangeListener { setZoom(value) }
	}

	init {
		Thread({ deleteLeftoverWorkDirectories(workDirectory.parent) }, "pdf-organizer-cleanup").apply { isDaemon = true }.start()
	}

	init {
		isOpaque = true
		background = OrganizerColors.workspace
		add(buildToolbar(), "growx")

		listScrollPane.apply {
			border = null
			horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
			viewport.background = OrganizerColors.workspace
			verticalScrollBar.unitIncrement = 28
			verticalScrollBar.putClientProperty("FlatLaf.style", "width: 11; thumbArc: 999; thumbInsets: 2,2,2,2; trackArc: 999")
			viewport.addChangeListener { scheduleThumbnailRequests() }
		}
		mainArea.isOpaque = false
		mainArea.add(emptyState, EMPTY_CARD)
		mainArea.add(listScrollPane, LIST_CARD)
		add(mainArea, "grow, push")

		installExternalFileDrop()
		installKeyBindings()
		syncViews()
	}

	// ------------------------------------------------------------ Public API for the hosting window

	fun handleEscape(): Boolean {
		when {
			drag != null -> finishDrag(commit = false)
			lightbox != null -> lightbox?.close()
			selection.isNotEmpty() -> clearSelection()
			else -> return false
		}
		return true
	}

	fun confirmClose(): Boolean {
		// Closing closes the source files, and the save that runs would fail.
		if (runningSaves > 0) {
			JOptionPane.showMessageDialog(this, "Espera a que terminen de guardarse los documentos.", "Organizar PDFs", JOptionPane.INFORMATION_MESSAGE)
			return false
		}
		val unsaved = documents.count(::isUnsaved)
		if (unsaved == 0) return true
		val choice = JOptionPane.showOptionDialog(
			this,
			if (unsaved == 1) "Hay 1 documento con cambios sin guardar." else "Hay $unsaved documentos con cambios sin guardar.",
			"Organizar PDFs",
			JOptionPane.DEFAULT_OPTION,
			JOptionPane.WARNING_MESSAGE,
			null,
			arrayOf("Cerrar sin guardar", "Cancelar"),
			"Cancelar",
		)
		return choice == 0
	}

	fun release() {
		if (released) return
		released = true
		frameTimer.stop()
		renderService.shutdown()
		saveExecutor.shutdown()
		imageCache.clear()
		val openSources = sources.toList()
		Thread({
			for (source in openSources) {
				source.lock.withLock { runCatching { source.document?.close() } }
			}
			runCatching { workDirectoryLock.close() }
			deleteDirectory(workDirectory)
		}, "pdf-organizer-cleanup").start()
	}

	fun importFiles(files: List<File>) = importFiles(files, null)

	// ------------------------------------------------------------ Layout

	private fun buildToolbar(): JPanel {
		fun separator() = JSeparator(SwingConstants.VERTICAL)

		return JPanel(MigLayout("insets 6 10 6 10, gap 2, aligny center", "", "[]")).apply {
			isOpaque = true
			background = OrganizerColors.card
			border = MatteBorder(0, 0, 1, 0, OrganizerColors.cardBorder)
			add(addFilesButton)
			add(separator(), "gapx 8 8, h 22!")
			add(undoButton)
			add(redoButton)
			add(separator(), "gapx 8 8, h 22!")
			add(rotateLeftButton)
			add(rotateRightButton)
			add(duplicateButton)
			add(extractButton)
			add(deleteButton)
			add(photoMarginButton)
			add(JLabel(), "pushx, growx")
			add(JLabel(svgIcon("svg/search.svg")), "gapright 2")
			add(zoomSlider, "w 150!")
			add(separator(), "gapx 8 8, h 22!")
			add(mergeAllButton)
			add(saveAllButton, "gapleft 6")
		}
	}

	private fun toolbarButton(iconPath: String, tooltip: String, text: String? = null, action: () -> Unit) =
		JButton(text, svgIcon(iconPath)).apply {
			toolTipText = tooltip
			putClientProperty("JButton.buttonType", "toolBarButton")
			isFocusable = false
			addActionListener { action() }
		}

	private fun installKeyBindings() {
		fun bind(keyStroke: String, action: () -> Unit) {
			val name = "pdfOrganizer.$keyStroke"
			getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke(keyStroke), name)
			actionMap.put(name, object : AbstractAction() {
				override fun actionPerformed(e: ActionEvent?) {
					if (KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner is JTextComponent) return
					if (lightbox != null || drag != null) return
					action()
				}
			})
		}

		bind("DELETE") { deleteSelection() }
		bind("BACK_SPACE") { deleteSelection() }
		bind("ctrl Z") { undo() }
		bind("ctrl Y") { redo() }
		bind("ctrl shift Z") { redo() }
		bind("ctrl A") { selectAllPages() }
		bind("ctrl D") { duplicateSelection() }
		bind("ctrl R") { rotateSelection(90) }
		bind("ctrl shift R") { rotateSelection(-90) }
		bind("ctrl O") { chooseFiles(null) }
		bind("SPACE") { orderedSelectedPages().firstOrNull()?.let { openLightbox(it.id) } }
		bind("LEFT") { moveSelectionFocus(-1, extend = false) }
		bind("RIGHT") { moveSelectionFocus(1, extend = false) }
		bind("shift LEFT") { moveSelectionFocus(-1, extend = true) }
		bind("shift RIGHT") { moveSelectionFocus(1, extend = true) }
		bind("ctrl EQUALS") { setZoom(zoom + 24) }
		bind("ctrl ADD") { setZoom(zoom + 24) }
		bind("ctrl MINUS") { setZoom(zoom - 24) }
		bind("ctrl SUBTRACT") { setZoom(zoom - 24) }
	}

	private fun installExternalFileDrop() {
		DropTarget(mainArea, DnDConstants.ACTION_COPY, object : DropTargetAdapter() {
			override fun dragEnter(event: DropTargetDragEvent) = handleDrag(event)

			override fun dragOver(event: DropTargetDragEvent) = handleDrag(event)

			override fun dragExit(event: DropTargetEvent?) = showDropFeedback(null)

			override fun drop(event: DropTargetDropEvent) {
				val screenPoint = Point(event.location).also { SwingUtilities.convertPointToScreen(it, mainArea) }
				val spot = resolveDropSpot(DragPayload.Files, screenPoint)
				showDropFeedback(null)
				if (released || !FileDropSupport.canContainDroppedFiles(event.transferable)) {
					event.rejectDrop()
					return
				}
				event.acceptDrop(DnDConstants.ACTION_COPY)
				val files = FileDropSupport.extractDroppedFiles(event.transferable)
				event.dropComplete(files.isNotEmpty())
				if (files.isNotEmpty())
					importFiles(files, spot)
			}

			private fun handleDrag(event: DropTargetDragEvent) {
				if (released || !FileDropSupport.canContainDroppedFiles(event.transferable)) {
					event.rejectDrag()
					return
				}
				event.acceptDrag(DnDConstants.ACTION_COPY)
				val screenPoint = Point(event.location).also { SwingUtilities.convertPointToScreen(it, mainArea) }
				showDropFeedback(resolveDropSpot(DragPayload.Files, screenPoint))
			}
		}, true)
	}

	private fun syncViews() {
		val liveIds = documents.mapTo(HashSet()) { it.id }
		rowViews.keys.retainAll(liveIds)
		val orderedRows = documents.map { document ->
			rowViews.getOrPut(document.id) { DocumentRowView(document.id) }.also { it.update(document) }
		}
		val currentRows = listPanel.components.filterIsInstance<DocumentRowView>()
		if (currentRows != orderedRows) {
			// Removing the focused strip moves the focus to the next text field, which turns off the page shortcuts.
			val focused = SwingUtilities.getWindowAncestor(this)?.mostRecentFocusOwner?.takeIf { SwingUtilities.isDescendingFrom(it, listPanel) }
			listPanel.removeAll()
			orderedRows.forEach { listPanel.add(it, "growx") }
			listPanel.add(newDocumentZone, "growx, h 64!")
			if (focused != null)
				(focused.takeIf { SwingUtilities.isDescendingFrom(it, listPanel) } ?: orderedRows.firstOrNull()?.strip)?.requestFocusInWindow()
		}
		mainCards.show(mainArea, if (documents.isEmpty() && pendingLoads == 0) EMPTY_CARD else LIST_CARD)
		listPanel.revalidate()
		listPanel.repaint()
		updateToolbarState()
		lightbox?.onDocumentsChanged()
		scheduleThumbnailRequests()
	}

	private fun updateToolbarState() {
		val hasSelection = selection.isNotEmpty()
		undoButton.isEnabled = undoStack.isNotEmpty()
		redoButton.isEnabled = redoStack.isNotEmpty()
		rotateLeftButton.isEnabled = hasSelection
		rotateRightButton.isEnabled = hasSelection
		duplicateButton.isEnabled = hasSelection
		extractButton.isEnabled = hasSelection
		deleteButton.isEnabled = hasSelection
		photoMarginButton.isEnabled = orderedSelectedPages().any { it.source.kind == OrganizerSourceKind.IMAGE }
		mergeAllButton.isEnabled = documents.size > 1
		saveAllButton.isEnabled = documents.isNotEmpty()
	}

	// ------------------------------------------------------------ Animation

	private fun requestFrames(durationMs: Int = 0) {
		if (released) return
		framesUntilNanos = max(framesUntilNanos, System.nanoTime() + durationMs * 1_000_000L)
		if (!frameTimer.isRunning) {
			lastFrameNanos = System.nanoTime()
			frameTimer.start()
		}
	}

	private fun onFrame() {
		val now = System.nanoTime()
		val deltaMs = ((now - lastFrameNanos) / 1_000_000f).coerceIn(1f, 48f)
		lastFrameNanos = now
		var active = now < framesUntilNanos
		for (row in rowViews.values) {
			if (row.strip.advanceAnimation(deltaMs)) active = true
			else if (now < framesUntilNanos) row.strip.repaint()
		}
		lightbox?.let { if (it.advance(deltaMs)) active = true }
		drag?.let { activeDrag ->
			activeDrag.pickup = min(1f, activeDrag.pickup + deltaMs / 140f)
			autoscrollDuringDrag(deltaMs)
			dragLayer.repaint()
			active = true
		}
		if (status.advance(deltaMs)) active = true
		if (!active) frameTimer.stop()
	}

	// ------------------------------------------------------------ Thumbnails

	private fun deviceScale(): Float = (graphicsConfiguration?.defaultTransform?.scaleY ?: 1.0).toFloat()

	private fun thumbnailBoxWidth() = (zoom * 0.8f).roundToInt()

	private fun scheduleThumbnailRequests() {
		if (thumbnailRequestScheduled || released) return
		thumbnailRequestScheduled = true
		SwingUtilities.invokeLater {
			thumbnailRequestScheduled = false
			if (!released) submitThumbnailRequests()
		}
	}

	private fun submitThumbnailRequests() {
		val scale = deviceScale()
		val requests = ArrayList<PageRenderRequest>()
		val queued = HashSet<PageImageKey>()

		fun want(page: OrganizerPage, large: Boolean, boxWidth: Float, boxHeight: Float) {
			if (page.source.kind == OrganizerSourceKind.BLANK) return
			val key = PageImageKey(page.source, page.pageIndex, large)
			if (key in imageCache.failed || !queued.add(key)) return
			val wantedScale = renderScaleToFit(page.size, boxWidth, boxHeight) * scale
			val cached = imageCache[key]
			if (cached != null && cached.scale >= wantedScale * 0.92f && cached.scale <= wantedScale * 2.3f) return
			requests += PageRenderRequest(key, wantedScale)
		}

		val paperWidth = (thumbnailBoxWidth() - PAPER_INSET * 2).toFloat()
		val paperHeight = (zoom - PAPER_INSET * 2).toFloat()
		lightbox?.let { box -> box.wantedPages().forEach { want(it, large = true, box.pageBoxWidth, box.pageBoxHeight) } }
		val visibleRows = rowViews.values.filter { !it.strip.visibleRect.isEmpty }
		for (row in visibleRows)
			row.strip.pageIndicesIn(row.strip.visibleRect).forEach { want(row.strip.pages[it], false, paperWidth, paperHeight) }
		// Prefetch one screen around what is visible, so slow scrolling never shows empty pages.
		for (row in visibleRows) {
			val visible = row.strip.visibleRect
			val around = Rectangle(visible.x - visible.width, visible.y - visible.height, visible.width * 3, visible.height * 3)
			row.strip.pageIndicesIn(around).forEach { want(row.strip.pages[it], false, paperWidth, paperHeight) }
		}
		val viewport = listScrollPane.viewport
		val nearRows = Rectangle(0, viewport.viewPosition.y - viewport.height / 2, viewport.width, viewport.height * 2)
		for (row in rowViews.values) {
			if (row in visibleRows || !row.bounds.intersects(nearRows)) continue
			val viewportOfStrip = row.stripScroll.viewport
			val area = Rectangle(viewportOfStrip.viewPosition, viewportOfStrip.size.takeIf { it.width > 0 } ?: Dimension(width, zoom))
			row.strip.pageIndicesIn(area).forEach { want(row.strip.pages[it], false, paperWidth, paperHeight) }
		}
		renderService.submit(requests)
	}

	private fun onPageRendered(request: PageRenderRequest, image: BufferedImage?) {
		if (released) return
		if (image == null)
			imageCache.failed += request.key
		else
			imageCache.put(request.key, PageImage(image, request.scale))
		rowViews.values.forEach { it.strip.repaint() }
		lightbox?.repaint()
		dragLayer.repaint()
		requestFrames(PageImageCache.FADE_MS.toInt() + 20)
		// The render service drops requests for pages that are rendering. If the zoom changed meanwhile, this asks again.
		scheduleThumbnailRequests()
	}

	private fun thumbnailFor(page: OrganizerPage): Pair<BufferedImage, Float>? {
		val smallKey = PageImageKey(page.source, page.pageIndex, false)
		imageCache[smallKey]?.let { return it.image to imageCache.fadeIn(smallKey) }
		val largeKey = PageImageKey(page.source, page.pageIndex, true)
		return imageCache[largeKey]?.let { it.image to 1f }
	}

	private fun renderFailed(page: OrganizerPage) = PageImageKey(page.source, page.pageIndex, false) in imageCache.failed

	// ------------------------------------------------------------ Loading files

	private fun chooseFiles(spot: DropSpot?) {
		SystemFileChooser().apply {
			stateStoreID = "pdf-organizer-input"
			dialogTitle = "Añadir PDFs o imágenes"
			isMultiSelectionEnabled = true
			isAcceptAllFileFilterUsed = false
			fileFilter = FileNameExtensionFilter("PDF e imágenes", "pdf", "jpg", "jpeg", "png")
			if (showOpenDialog(this@PdfOrganizerWorkspace) == SystemFileChooser.APPROVE_OPTION)
				importFiles(selectedFiles.toList(), spot)
		}
	}

	private fun importFiles(files: List<File>, spot: DropSpot?) {
		if (released) return
		val accepted = files.map { it.absoluteFile }.filter { it.isFile && it.extension.lowercase() in supportedExtensions }
		if (accepted.isEmpty()) {
			if (files.isNotEmpty())
				status.showError("Solo se pueden añadir archivos PDF, JPG y PNG.")
			return
		}
		val sourceIds = accepted.map { nextSourceId++ }
		pendingLoads++
		status.showBusy(if (accepted.size == 1) "Abriendo ${accepted.single().name}…" else "Abriendo ${accepted.size} archivos…")
		syncViews()

		object : SwingWorker<List<Pair<File, Result<OrganizerSource>>>, Unit>() {
			override fun doInBackground(): List<Pair<File, Result<OrganizerSource>>> =
				accepted.zip(sourceIds).map { (file, id) -> file to runCatching { loadSource(file, id) } }

			override fun done() {
				pendingLoads--
				val results = runCatching { get() }.getOrElse { throwable -> accepted.map { it to Result.failure(throwable) } }
				val loaded = results.mapNotNull { it.second.getOrNull() }
				if (released) {
					loaded.forEach { source -> runCatching { source.document?.close() } }
					return
				}
				sources += loaded
				if (loaded.isNotEmpty())
					addLoadedSources(loaded, spot)
				else
					syncViews()
				val failures = results.filter { it.second.isFailure }
				when {
					failures.isNotEmpty() -> status.showError(
						failures.joinToString("  ·  ") { (file, result) ->
							"${file.name}: ${checkNotNull(result.exceptionOrNull()).pdfUtilityReadableMessage()}"
						}
					)
					else -> {
						val pageCount = loaded.sumOf { it.pageSizes.size }
						status.showInfo(
							if (loaded.size == 1)
								"${loaded.single().displayName}: ${pagesText(pageCount)}"
							else
								"${loaded.size} archivos añadidos: ${pagesText(pageCount)}"
						)
					}
				}
			}
		}.execute()
	}

	private fun loadSource(file: File, id: Int): OrganizerSource {
		val extension = file.extension.lowercase()
		// Work on a copy: the original stays unlocked, and the user can save over it.
		val workingCopy = workDirectory.resolve("source_$id.$extension").toFile()
		Files.copy(file.toPath(), workingCopy.toPath(), StandardCopyOption.REPLACE_EXISTING)
		val color = OrganizerColors.sourcePalette[(id - 1) % OrganizerColors.sourcePalette.size]
		if (extension == "pdf") {
			val document = try {
				Loader.loadPDF(workingCopy, IOUtils.createTempFileOnlyStreamCache())
			} catch (_: InvalidPasswordException) {
				error("El PDF está protegido con contraseña.")
			}
			try {
				require(!document.isEncrypted) { "El PDF está protegido con contraseña o restricciones." }
				require(document.numberOfPages > 0) { "El PDF no tiene páginas." }
				val sizes = document.pages.map { page ->
					val box = page.cropBox
					PageSize(max(1f, box.width), max(1f, box.height)).rotated(page.rotation)
				}
				return OrganizerSource(id, OrganizerSourceKind.PDF, file, workingCopy, document, sizes, color)
			} catch (throwable: Throwable) {
				document.close()
				throw throwable
			}
		}
		val (width, height) = readImageDimensions(workingCopy) ?: error("No se pudo leer la imagen.")
		val scale = IMAGE_PAGE_LONG_SIDE / max(width, height)
		return OrganizerSource(id, OrganizerSourceKind.IMAGE, file, workingCopy, null, listOf(PageSize(width * scale, height * scale)), color)
	}

	private fun addLoadedSources(loaded: List<OrganizerSource>, spot: DropSpot?) {
		val pagesBySource = loaded.map { source -> source to List(source.pageSizes.size) { OrganizerPage(newEntityId(), source, it) } }
		val target = (spot as? DropSpot.IntoDocument)?.let { intoSpot -> documents.firstOrNull { it.id == intoSpot.documentId }?.let { it to intoSpot.index } }
		if (target != null) {
			val (targetDocument, index) = target
			val inserted = pagesBySource.flatMap { it.second }
			applyEdit(
				documents.map { document ->
					if (document.id != targetDocument.id)
						document
					else
						document.copy(pages = document.pages.toMutableList().apply { addAll(index.coerceIn(0, size), inserted) })
				}
			)
			setSelection(inserted.map { it.id })
			rowViews[targetDocument.id]?.strip?.scrollToPage(index.coerceIn(0, targetDocument.pages.size))
			return
		}
		val position = ((spot as? DropSpot.NewDocument)?.position ?: documents.size).coerceIn(0, documents.size)
		val newDocuments = pagesBySource.map { (source, pages) ->
			OrganizerDocument(newEntityId(), pages).also { document ->
				documentNames[document.id] = checkNotNull(source.originalFile).nameWithoutExtension
				if (source.kind == OrganizerSourceKind.PDF)
					savedDocuments[document.id] = pages to documentName(document.id)
			}
		}
		applyEdit(documents.take(position) + newDocuments + documents.drop(position))
		scrollToDocument(newDocuments.first().id)
	}

	// ------------------------------------------------------------ Edits

	private fun newEntityId() = nextEntityId++

	private fun applyEdit(newDocuments: List<OrganizerDocument>) {
		val cleaned = newDocuments.filter { it.pages.isNotEmpty() }
		rowViews.values.forEach { it.strip.clearSpawnHintsAfterSync = true }
		if (cleaned == documents) {
			rowViews.values.forEach { it.strip.clearSpawnHints() }
			return
		}
		undoStack.addLast(documents)
		while (undoStack.size > 300) undoStack.removeFirst()
		redoStack.clear()
		setDocuments(cleaned)
	}

	private fun setDocuments(newDocuments: List<OrganizerDocument>) {
		documents = newDocuments
		val livePages = newDocuments.flatMapTo(HashSet()) { document -> document.pages.map { it.id } }
		selection.retainAll(livePages)
		if (selectionAnchor !in livePages) selectionAnchor = selection.firstOrNull()
		if (selectionFocus !in livePages) selectionFocus = selectionAnchor
		syncViews()
		rowViews.values.forEach { it.strip.clearSpawnHints() }
	}

	private fun undo() {
		val previous = undoStack.removeLastOrNull() ?: return
		redoStack.addLast(documents)
		setDocuments(previous)
		status.showInfo("Deshecho")
	}

	private fun redo() {
		val next = redoStack.removeLastOrNull() ?: return
		undoStack.addLast(documents)
		setDocuments(next)
		status.showInfo("Rehecho")
	}

	private fun documentName(documentId: Long) = documentNames[documentId]?.takeIf(String::isNotBlank) ?: "documento"

	private fun nextFreeName(name: String): String {
		val base = name.replace(Regex("_\\d+$"), "").ifBlank { "documento" }
		val usedNames = documents.mapTo(HashSet()) { documentName(it.id).lowercase() }
		return generateSequence(2) { it + 1 }.map { "${base}_$it" }.first { it.lowercase() !in usedNames }
	}

	private fun isUnsaved(document: OrganizerDocument) = savedDocuments[document.id] != document.pages to documentName(document.id)

	private fun pagesText(count: Int) = if (count == 1) "1 página" else "$count páginas"

	private fun documentOf(pageId: Long) = documents.firstOrNull { document -> document.pages.any { it.id == pageId } }

	private fun rotatePages(pageIds: Set<Long>, delta: Int) {
		if (pageIds.isEmpty()) return
		applyEdit(
			documents.map { document ->
				document.copy(pages = document.pages.map { if (it.id in pageIds) it.copy(rotation = Math.floorMod(it.rotation + delta, 360)) else it })
			}
		)
	}

	private fun askPhotoMargin() {
		val photos = orderedSelectedPages().filter { it.source.kind == OrganizerSourceKind.IMAGE }
		if (photos.isEmpty()) return
		val spinner = JSpinner(SpinnerNumberModel(photos.first().photoMarginMm.toDouble(), 0.0, MAX_PHOTO_MARGIN_MM.toDouble(), 1.0)).apply {
			editor = JSpinner.NumberEditor(this, "0.#")
		}
		val panel = JPanel(MigLayout("insets 0, novisualpadding, gap 8", "[][90!]", "[]")).apply {
			add(JLabel("Margen (mm):"))
			add(spinner, "growx")
		}
		if (JOptionPane.showConfirmDialog(this, panel, "Margen de fotos", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE) != JOptionPane.OK_OPTION) return
		try {
			spinner.commitEdit()
		} catch (_: java.text.ParseException) {
			JOptionPane.showMessageDialog(this, "Introduce un margen entre 0 y 100 mm.", "Margen de fotos", JOptionPane.ERROR_MESSAGE)
			return
		}
		setPhotoMargin(photos.mapTo(HashSet()) { it.id }, (spinner.value as Number).toFloat())
	}

	private fun setPhotoMargin(pageIds: Set<Long>, marginMm: Float) {
		require(marginMm in 0f..MAX_PHOTO_MARGIN_MM)
		applyEdit(
			documents.map { document ->
				document.copy(
					pages = document.pages.map { page ->
						if (page.id in pageIds && page.source.kind == OrganizerSourceKind.IMAGE) page.copy(photoMarginMm = marginMm) else page
					},
				)
			},
		)
	}

	private fun deletePages(pageIds: Set<Long>) {
		if (pageIds.isEmpty()) return
		val removedDocuments = documents.count { document -> document.pages.all { it.id in pageIds } }
		applyEdit(documents.map { document -> document.copy(pages = document.pages.filterNot { it.id in pageIds }) })
		status.showInfo(
			buildString {
				append(if (pageIds.size == 1) "Página eliminada" else "${pageIds.size} páginas eliminadas")
				if (removedDocuments > 0) append(if (removedDocuments == 1) " y documento quitado" else " y $removedDocuments documentos quitados")
			},
			"Deshacer" to ::undo,
		)
	}

	private fun duplicatePages(pageIds: Set<Long>) {
		if (pageIds.isEmpty()) return
		val copies = ArrayList<Long>()
		applyEdit(
			documents.map { document ->
				document.copy(
					pages = document.pages.flatMap { page ->
						if (page.id in pageIds) listOf(page, page.copy(id = newEntityId()).also { copies += it.id }) else listOf(page)
					}
				)
			}
		)
		setSelection(copies)
	}

	private fun insertBlankPageAfter(pageId: Long) {
		val document = documentOf(pageId) ?: return
		val neighbour = document.pages.first { it.id == pageId }
		val neighbourSize = neighbour.size.rotated(neighbour.rotation)
		val blank = OrganizerPage(newEntityId(), blankSource, 0, if (neighbourSize.width > neighbourSize.height) 90 else 0)
		val index = document.pages.indexOf(neighbour) + 1
		applyEdit(documents.map { if (it.id == document.id) it.copy(pages = it.pages.toMutableList().apply { add(index, blank) }) else it })
		setSelection(listOf(blank.id))
	}

	private fun movePages(pageIds: List<Long>, spot: DropSpot, dropScreenPoint: Point?) {
		val idSet = pageIds.toSet()
		val pagesById = documents.flatMap { it.pages }.associateBy { it.id }
		val moving = pageIds.mapNotNull { pagesById[it] }
		if (moving.isEmpty()) return
		when (spot) {
			is DropSpot.IntoDocument -> {
				val target = documents.firstOrNull { it.id == spot.documentId } ?: return
				val index = spot.index - target.pages.take(spot.index).count { it.id in idSet }
				if (dropScreenPoint != null)
					rowViews[target.id]?.strip?.addSpawnHints(idSet, dropScreenPoint)
				applyEdit(
					documents.map { document ->
						val remaining = document.pages.filterNot { it.id in idSet }
						if (document.id != target.id)
							document.copy(pages = remaining)
						else
							document.copy(pages = remaining.toMutableList().apply { addAll(index.coerceIn(0, size), moving) })
					}
				)
			}
			is DropSpot.NewDocument -> {
				val origin = documentOf(moving.first().id) ?: return
				val newDocument = OrganizerDocument(newEntityId(), moving)
				documentNames[newDocument.id] = nextFreeName(documentName(origin.id))
				applyEdit(
					buildList {
						documents.forEachIndexed { index, document ->
							if (index == spot.position) add(newDocument)
							add(document.copy(pages = document.pages.filterNot { it.id in idSet }))
						}
						if (spot.position >= documents.size) add(newDocument)
					}
				)
				scrollToDocument(newDocument.id)
			}
		}
	}

	private fun scrollToDocument(documentId: Long) = SwingUtilities.invokeLater {
		rowViews[documentId]?.let { row -> listPanel.scrollRectToVisible(row.bounds) }
	}

	private fun moveDocument(documentId: Long, position: Int) {
		val from = documents.indexOfFirst { it.id == documentId }
		if (from < 0) return
		val reordered = documents.toMutableList()
		val moved = reordered.removeAt(from)
		reordered.add((if (position > from) position - 1 else position).coerceIn(0, reordered.size), moved)
		applyEdit(reordered)
	}

	private fun splitDocumentBefore(documentId: Long, index: Int) {
		val document = documents.firstOrNull { it.id == documentId } ?: return
		if (index !in 1 until document.pages.size) return
		val second = OrganizerDocument(newEntityId(), document.pages.drop(index))
		documentNames[second.id] = nextFreeName(documentName(documentId))
		applyEdit(documents.flatMap { if (it.id == documentId) listOf(it.copy(pages = it.pages.take(index)), second) else listOf(it) })
		status.showInfo("Documento dividido en dos", "Deshacer" to ::undo)
	}

	private fun splitDocumentEvery(documentId: Long, chunkSize: Int) {
		val document = documents.firstOrNull { it.id == documentId } ?: return
		val chunks = document.pages.chunked(chunkSize)
		if (chunks.size < 2) return
		val parts = chunks.drop(1).map { chunk ->
			OrganizerDocument(newEntityId(), chunk).also { documentNames[it.id] = "" }
		}
		val base = documentName(documentId).replace(Regex("_\\d+$"), "")
		val usedNames = documents.filter { it.id != documentId }.mapTo(HashSet()) { documentName(it.id).lowercase() }
		var counter = 2
		for (part in parts) {
			while ("${base}_$counter".lowercase() in usedNames) counter++
			documentNames[part.id] = "${base}_${counter++}"
		}
		applyEdit(documents.flatMap { if (it.id == documentId) listOf(it.copy(pages = chunks.first())) + parts else listOf(it) })
		status.showInfo("Documento dividido en ${chunks.size} partes", "Deshacer" to ::undo)
	}

	private fun askSplitEvery(documentId: Long) {
		val document = documents.firstOrNull { it.id == documentId } ?: return
		if (document.pages.size < 2) return
		val spinner = JSpinner(SpinnerNumberModel(min(2, document.pages.size - 1), 1, document.pages.size - 1, 1))
		val panel = JPanel(MigLayout("insets 0, gap 8", "[][80!]", "[]")).apply {
			add(JLabel("Páginas por documento:"))
			add(spinner)
		}
		val choice = JOptionPane.showConfirmDialog(this, panel, "Dividir cada N páginas", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE)
		if (choice == JOptionPane.OK_OPTION)
			splitDocumentEvery(documentId, (spinner.value as Number).toInt())
	}

	private fun reverseDocument(documentId: Long) {
		applyEdit(documents.map { if (it.id == documentId) it.copy(pages = it.pages.reversed()) else it })
	}

	private fun duplicateDocument(documentId: Long) {
		val document = documents.firstOrNull { it.id == documentId } ?: return
		val copy = OrganizerDocument(newEntityId(), document.pages.map { it.copy(id = newEntityId()) })
		documentNames[copy.id] = "${documentName(documentId)}_copia"
		applyEdit(documents.flatMap { if (it.id == documentId) listOf(it, copy) else listOf(it) })
	}

	private fun mergeWithNext(documentId: Long) {
		val index = documents.indexOfFirst { it.id == documentId }
		val next = documents.getOrNull(index + 1) ?: return
		applyEdit(
			documents.mapNotNull { document ->
				when (document.id) {
					documentId -> document.copy(pages = document.pages + next.pages)
					next.id -> null
					else -> document
				}
			}
		)
	}

	private fun mergeAllDocuments() {
		if (documents.size < 2) return
		val first = documents.first()
		applyEdit(listOf(first.copy(pages = documents.flatMap { it.pages })))
		status.showInfo("Documentos unidos en ${documentName(first.id)}", "Deshacer" to ::undo)
	}

	private fun removeDocument(documentId: Long) {
		applyEdit(documents.filterNot { it.id == documentId })
		status.showInfo("Documento quitado", "Deshacer" to ::undo)
	}

	private fun setZoom(value: Int) {
		val clamped = value.coerceIn(MIN_ZOOM, MAX_ZOOM)
		if (clamped == zoom) return
		zoom = clamped
		if (zoomSlider.value != zoom) zoomSlider.value = zoom
		rowViews.values.forEach { it.strip.onZoomChanged() }
		listPanel.revalidate()
		scheduleThumbnailRequests()
	}

	private fun zoomBy(wheelRotation: Double) = setZoom((zoom * (1.0 - wheelRotation * 0.08)).roundToInt())

	// ------------------------------------------------------------ Selection

	private fun orderedSelectedPages() = documents.flatMap { it.pages }.filter { it.id in selection }

	private fun selectionChanged() {
		rowViews.values.forEach { it.strip.repaint() }
		updateToolbarState()
	}

	private fun setSelection(pageIds: Collection<Long>) {
		selection.clear()
		selection.addAll(pageIds)
		selectionAnchor = pageIds.firstOrNull()
		selectionFocus = selectionAnchor
		selectionChanged()
	}

	private fun selectOnly(pageId: Long) = setSelection(listOf(pageId))

	private fun toggleSelection(pageId: Long) {
		if (!selection.remove(pageId)) selection.add(pageId)
		selectionAnchor = pageId
		selectionFocus = pageId
		selectionChanged()
	}

	private fun selectRangeTo(documentId: Long, index: Int, additive: Boolean) {
		val document = documents.firstOrNull { it.id == documentId } ?: return
		val anchorIndex = selectionAnchor?.let { anchor -> document.pages.indexOfFirst { it.id == anchor } } ?: -1
		if (anchorIndex < 0) {
			document.pages.getOrNull(index)?.let { selectOnly(it.id) }
			return
		}
		val range = document.pages.subList(min(anchorIndex, index), max(anchorIndex, index) + 1).map { it.id }
		if (!additive) selection.clear()
		selection.addAll(range)
		selectionFocus = document.pages[index].id
		selectionChanged()
	}

	private fun clearSelection() = setSelection(emptyList())

	private fun selectAllPages() = setSelection(documents.flatMap { document -> document.pages.map { it.id } })

	private fun moveSelectionFocus(delta: Int, extend: Boolean) {
		val anchor = selectionAnchor ?: return
		val document = documentOf(anchor) ?: return
		val focus = selectionFocus?.takeIf { documentOf(it)?.id == document.id } ?: anchor
		val index = document.pages.indexOfFirst { it.id == focus }
		val next = document.pages.getOrNull(index + delta) ?: return
		if (extend) {
			val anchorIndex = document.pages.indexOfFirst { it.id == anchor }
			val nextIndex = index + delta
			selection.clear()
			selection.addAll(document.pages.subList(min(anchorIndex, nextIndex), max(anchorIndex, nextIndex) + 1).map { it.id })
			selectionFocus = next.id
			selectionChanged()
		} else {
			selectOnly(next.id)
		}
		rowViews[document.id]?.strip?.scrollToPage(index + delta)
	}

	private fun rotateSelection(delta: Int) = rotatePages(selection.toSet(), delta)

	private fun deleteSelection() = deletePages(selection.toSet())

	private fun duplicateSelection() = duplicatePages(selection.toSet())

	private fun extractSelection() {
		val pages = orderedSelectedPages()
		if (pages.isEmpty()) return
		val firstDocumentIndex = documents.indexOfFirst { document -> document.pages.any { it.id == pages.first().id } }
		movePages(pages.map { it.id }, DropSpot.NewDocument(firstDocumentIndex + 1), null)
	}

	private fun selectDocumentPages(documentId: Long) =
		setSelection(documents.firstOrNull { it.id == documentId }?.pages?.map { it.id }.orEmpty())

	// ------------------------------------------------------------ Drag and drop

	private fun resolveDropSpot(payload: DragPayload, screenPoint: Point): DropSpot? {
		if (documents.isEmpty())
			return if (payload is DragPayload.Document) null else DropSpot.NewDocument(0)
		val viewport = listScrollPane.viewport
		val viewportPoint = Point(screenPoint).also { SwingUtilities.convertPointFromScreen(it, viewport) }
		if (viewportPoint.x !in 0 until viewport.width || viewportPoint.y !in -80 until viewport.height + 80)
			return null
		val point = Point(screenPoint).also { SwingUtilities.convertPointFromScreen(it, listPanel) }
		val rows = documents.mapNotNull { rowViews[it.id] }
		if (payload is DragPayload.Document) {
			val from = documents.indexOfFirst { it.id == payload.documentId }
			val position = rows.count { it.y + it.height / 2 < point.y }
			return DropSpot.NewDocument(position).takeIf { position != from && position != from + 1 }
		}
		for (row in rows) {
			if (point.y < row.y || point.y >= row.y + row.height) continue
			val inStrip = SwingUtilities.convertPoint(listPanel, point, row.stripScroll).x >= 0
			val index = if (inStrip) row.strip.insertionIndexAt(SwingUtilities.convertPoint(listPanel, point, row.strip)) else row.strip.pages.size
			return DropSpot.IntoDocument(row.documentId, index)
		}
		return DropSpot.NewDocument(rows.count { it.y + it.height / 2 < point.y })
	}

	private fun showDropFeedback(spot: DropSpot?) {
		for (row in rowViews.values) {
			val into = (spot as? DropSpot.IntoDocument)?.takeIf { it.documentId == row.documentId }
			row.strip.setDropIndex(into?.index ?: -1)
			row.setDropHighlighted(into != null)
		}
		val newPosition = (spot as? DropSpot.NewDocument)?.position ?: -1
		listPanel.setDropBarPosition(if (newPosition in 0 until documents.size || drag?.payload is DragPayload.Document) newPosition else -1)
		newDocumentZone.highlighted = newPosition >= documents.size && documents.isNotEmpty()
		emptyState.highlighted = spot != null && documents.isEmpty()
	}

	private fun beginPagesDrag(pressedPage: OrganizerPage, screenPoint: Point) {
		if (pressedPage.id !in selection) selectOnly(pressedPage.id)
		startDrag(ActiveDrag(DragPayload.Pages(orderedSelectedPages().map { it.id }), screenPoint))
	}

	private fun beginDocumentDrag(row: DocumentRowView, screenPoint: Point) {
		val scale = deviceScale()
		val snapshotWidth = min(row.width, HEADER_WIDTH + thumbnailBoxWidth() * 3 + CELL_GAP * 3)
		val snapshot = BufferedImage((snapshotWidth * scale).roundToInt().coerceAtLeast(1), (row.height * scale).roundToInt().coerceAtLeast(1), BufferedImage.TYPE_INT_ARGB)
		snapshot.createGraphics().also { graphics ->
			graphics.scale(scale.toDouble(), scale.toDouble())
			graphics.clipRect(0, 0, snapshotWidth, row.height)
			row.paint(graphics)
			graphics.dispose()
		}
		val grabOffset = Point(screenPoint).also { SwingUtilities.convertPointFromScreen(it, row) }
		startDrag(ActiveDrag(DragPayload.Document(row.documentId, snapshot, grabOffset), screenPoint))
	}

	private fun startDrag(newDrag: ActiveDrag) {
		val layeredPane = rootPane?.layeredPane ?: return
		drag = newDrag
		layeredPane.setLayer(dragLayer, JLayeredPane.DRAG_LAYER)
		layeredPane.add(dragLayer)
		dragLayer.bounds = Rectangle(0, 0, layeredPane.width, layeredPane.height)
		rowViews.values.forEach {
			it.strip.clearHover()
			it.repaint()
		}
		updateDrag(newDrag.screenPoint)
		requestFrames()
	}

	private fun updateDrag(screenPoint: Point) {
		val activeDrag = drag ?: return
		activeDrag.screenPoint = screenPoint
		activeDrag.spot = resolveDropSpot(activeDrag.payload, screenPoint)
		showDropFeedback(activeDrag.spot)
		dragLayer.repaint()
		rowViews.values.forEach { it.strip.repaint() }
	}

	private fun finishDrag(commit: Boolean) {
		val activeDrag = drag ?: return
		drag = null
		dragLayer.parent?.let { parent ->
			parent.remove(dragLayer)
			parent.repaint()
		}
		showDropFeedback(null)
		val spot = activeDrag.spot
		if (commit && spot != null) {
			when (val payload = activeDrag.payload) {
				is DragPayload.Pages -> movePages(payload.pageIds, spot, activeDrag.screenPoint)
				is DragPayload.Document -> (spot as? DropSpot.NewDocument)?.let { moveDocument(payload.documentId, it.position) }
				DragPayload.Files -> Unit
			}
		}
		rowViews.values.forEach { it.repaint() }
	}

	private fun draggedPageIds(): Set<Long> = (drag?.payload as? DragPayload.Pages)?.pageIds?.toSet().orEmpty()

	private fun autoscrollDuringDrag(deltaMs: Float) {
		val activeDrag = drag ?: return
		val edge = 56
		val frameFactor = deltaMs / 16f
		var scrolled = false

		fun speedFor(position: Int, length: Int): Int = when {
			position < edge -> -((edge - position).coerceAtMost(edge * 2) * 0.45f * frameFactor).roundToInt()
			position > length - edge -> ((position - (length - edge)).coerceAtMost(edge * 2) * 0.45f * frameFactor).roundToInt()
			else -> 0
		}

		val viewport = listScrollPane.viewport
		val viewportPoint = Point(activeDrag.screenPoint).also { SwingUtilities.convertPointFromScreen(it, viewport) }
		if (viewportPoint.x in 0 until viewport.width) {
			val speed = speedFor(viewportPoint.y, viewport.height)
			if (speed != 0) {
				val maxY = max(0, listPanel.height - viewport.height)
				val position = viewport.viewPosition
				val newY = (position.y + speed).coerceIn(0, maxY)
				if (newY != position.y) {
					viewport.viewPosition = Point(position.x, newY)
					scrolled = true
				}
			}
		}
		if (activeDrag.payload !is DragPayload.Document) {
			val row = rowViews.values.firstOrNull { row ->
				val point = Point(activeDrag.screenPoint).also { SwingUtilities.convertPointFromScreen(it, row.stripScroll) }
				!row.strip.expanded && point.y in 0 until row.stripScroll.height && point.x in -edge until row.stripScroll.width + edge
			}
			if (row != null) {
				val stripViewport = row.stripScroll.viewport
				val point = Point(activeDrag.screenPoint).also { SwingUtilities.convertPointFromScreen(it, stripViewport) }
				val speed = speedFor(point.x, stripViewport.width)
				if (speed != 0) {
					val maxX = max(0, row.strip.width - stripViewport.width)
					val position = stripViewport.viewPosition
					val newX = (position.x + speed).coerceIn(0, maxX)
					if (newX != position.x) {
						stripViewport.viewPosition = Point(newX, position.y)
						scrolled = true
					}
				}
			}
		}
		if (scrolled) updateDrag(activeDrag.screenPoint)
	}

	// ------------------------------------------------------------ Saving

	private fun sanitizedName(documentId: Long) =
		documentName(documentId).replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().trimEnd('.').ifBlank { "documento" }

	private fun defaultSaveDirectory(document: OrganizerDocument?): File? =
		lastSaveDirectory ?: document?.pages?.firstNotNullOfOrNull { it.source.originalFile?.absoluteFile?.parentFile }
			?: sources.firstNotNullOfOrNull { it.originalFile?.absoluteFile?.parentFile }

	private fun saveDocument(documentId: Long) {
		val document = documents.firstOrNull { it.id == documentId } ?: return
		val directory = defaultSaveDirectory(document)
		val chooser = SystemFileChooser().apply {
			dialogTitle = "Guardar PDF"
			isAcceptAllFileFilterUsed = false
			fileFilter = FileNameExtensionFilter("Archivos PDF", "pdf")
			if (directory != null) currentDirectory = directory
			selectedFile = File(directory, "${sanitizedName(documentId)}.pdf")
			// The Windows dialog adds the extension before it asks about replacing a file.
			putPlatformProperty(SystemFileChooser.WINDOWS_DEFAULT_EXTENSION, "pdf")
		}
		if (chooser.showSaveDialog(this) != SystemFileChooser.APPROVE_OPTION) return
		var target = chooser.selectedFile ?: return
		if (!target.name.endsWith(".pdf", ignoreCase = true)) {
			// The dialog asked about the name without ".pdf".
			target = File(target.parentFile, "${target.name}.pdf")
			if (target.exists() && !confirmReplace("Ya existe ${target.name} en la carpeta.", "Guardar PDF")) return
		}
		lastSaveDirectory = target.parentFile
		exportInBackground(listOf(ExportJob(documentId, document.pages, documentName(documentId), target)))
	}

	private fun saveAllDocuments() {
		if (documents.isEmpty()) return
		val chooser = SystemFileChooser().apply {
			dialogTitle = "Guardar todos los documentos en…"
			approveButtonText = "Guardar aquí"
			fileSelectionMode = SystemFileChooser.DIRECTORIES_ONLY
			defaultSaveDirectory(documents.first())?.let { currentDirectory = it }
		}
		if (chooser.showOpenDialog(this) != SystemFileChooser.APPROVE_OPTION) return
		val directory = chooser.selectedFile ?: return
		lastSaveDirectory = directory
		val reservedNames = HashSet<String>()
		val jobs = documents.map { document ->
			val base = sanitizedName(document.id)
			var name = "$base.pdf"
			var counter = 2
			while (!reservedNames.add(name.lowercase())) name = "${base}_${counter++}.pdf"
			ExportJob(document.id, document.pages, documentName(document.id), File(directory, name))
		}
		val existing = jobs.count { it.target.exists() }
		if (existing > 0) {
			val message = if (existing == 1) "Ya existe 1 de estos archivos en la carpeta." else "Ya existen $existing de estos archivos en la carpeta."
			if (!confirmReplace(message, "Guardar todos")) return
		}
		exportInBackground(jobs)
	}

	private fun confirmReplace(message: String, title: String): Boolean = JOptionPane.showOptionDialog(
		this,
		message,
		title,
		JOptionPane.DEFAULT_OPTION,
		JOptionPane.WARNING_MESSAGE,
		null,
		arrayOf("Reemplazar", "Cancelar"),
		"Cancelar",
	) == 0

	private fun openInViewer(documentId: Long) {
		val document = documents.firstOrNull { it.id == documentId } ?: return
		val target = workDirectory.resolve("vista_${newEntityId()}_${sanitizedName(documentId)}.pdf").toFile()
		status.showBusy("Preparando la vista previa…")
		object : SwingWorker<Unit, Unit>() {
			override fun doInBackground() = exportPages(document.pages, documentName(documentId), target)

			override fun done() {
				if (released) return
				runCatching { get() }.fold(
					onSuccess = {
						status.clear()
						runCatching { openFileForUser(target) }.onFailure { status.showError(it.pdfUtilityReadableMessage()) }
					},
					onFailure = { status.showError("No se pudo preparar la vista previa: ${it.pdfUtilityReadableMessage()}") },
				)
			}
		}.execute()
	}

	private fun exportInBackground(jobs: List<ExportJob>) {
		status.showBusy(if (jobs.size == 1) "Guardando ${jobs.single().target.name}…" else "Guardando ${jobs.size} documentos…")
		runningSaves++
		object : SwingWorker<List<Result<File>>, Unit>() {
			override fun doInBackground(): List<Result<File>> = jobs.map { job ->
				runCatching {
					exportPages(job.pages, job.title, job.target)
					job.target
				}
			}

			override fun done() {
				runningSaves--
				if (released) return
				val results = runCatching { get() }.getOrElse { throwable -> jobs.map { Result.failure(throwable) } }
				results.zip(jobs).forEach { (result, job) ->
					if (result.isSuccess)
						savedDocuments[job.documentId] = job.pages to job.title
				}
				documents.forEach { document -> rowViews[document.id]?.update(document) }
				val failures = results.mapNotNull { it.exceptionOrNull() }
				val savedFiles = results.mapNotNull { it.getOrNull() }
				when {
					failures.isNotEmpty() -> status.showError(
						"No se pudo guardar ${if (failures.size == 1) "1 documento" else "${failures.size} documentos"}: ${failures.first().pdfUtilityReadableMessage()}"
					)
					savedFiles.size == 1 -> savedFiles.single().let { file ->
						status.showSuccess(
							"Guardado ${file.name}",
							"Abrir" to { runCatching { openFileForUser(file) } },
							"Mostrar en la carpeta" to { runCatching { openFileInOSExplorer(file.toPath()) } },
						)
					}
					else -> savedFiles.first().parentFile.let { folder ->
						status.showSuccess(
							"Guardados ${savedFiles.size} documentos en ${folder.name}",
							"Abrir la carpeta" to { runCatching { openFileInOSExplorer(folder.toPath()) } },
						)
					}
				}
				jobs.filter { job -> results[jobs.indexOf(job)].isSuccess }.forEach { rowViews[it.documentId]?.flashSaved() }
			}
		}.also(saveExecutor::execute)
	}

	/**
	 * Runs off the EDT. Each export loads its own copy of every source PDF, because it changes the fields and annotations of the pages.
	 * The copies of the thumbnails stay as they are.
	 */
	private fun exportPages(pages: List<OrganizerPage>, title: String, target: File) {
		require(pages.isNotEmpty()) { "El documento no tiene páginas." }
		val directory = target.absoluteFile.parentFile.toPath()
		Files.createDirectories(directory)
		val temporary = Files.createTempFile(directory, ".organizar_pdfs_", ".pdf")
		val sourceDocuments = LinkedHashMap<OrganizerSource, PDDocument>()
		try {
			PDDocument(IOUtils.createTempFileOnlyStreamCache()).use { output ->
				output.documentInformation.title = title
				val images = HashMap<OrganizerSource, PDImageXObject>()
				val outputPageOf = HashMap<COSDictionary, PDPage>()
				for (page in pages) {
					val exported = when (page.source.kind) {
						OrganizerSourceKind.PDF -> {
							val sourceDocument = sourceDocuments.getOrPut(page.source) {
								Loader.loadPDF(checkNotNull(page.source.workingCopy), IOUtils.createTempFileOnlyStreamCache())
							}
							val sourcePage = sourceDocument.getPage(page.pageIndex)
							output.importPage(sourcePage).also {
								it.resources = sourcePage.resources
								if (outputPageOf.putIfAbsent(sourcePage.cosObject, it) == null)
									resolveNamedDestinations(it, sourceDocument)
								else
									copyAnnotationsOfRepeatedPage(it, sourceDocument)
							}
						}
						OrganizerSourceKind.IMAGE -> {
							val size = page.size
							PDPage(PDRectangle(size.width, size.height)).also { pdfPage ->
								output.addPage(pdfPage)
								val image = images.getOrPut(page.source) {
									PDImageXObject.createFromFileByExtension(checkNotNull(page.source.workingCopy), output)
								}
								val bounds = page.photoBounds()
								PDPageContentStream(output, pdfPage).use { content -> content.drawImage(image, bounds.x, bounds.y, bounds.width, bounds.height) }
							}
						}
						OrganizerSourceKind.BLANK -> PDPage(PDRectangle.A4).also(output::addPage)
					}
					exported.rotation = Math.floorMod(exported.rotation + page.rotation, 360)
				}
				copyFormFields(output, sourceDocuments.values)
				copyDocumentJavaScript(output, sourceDocuments.values)
				copyBookmarks(output, sourceDocuments.values, outputPageOf)
				copyOptionalContent(output, sourceDocuments.values)
				detachFromSourcePages(output, outputPageOf)
				output.save(temporary.toFile(), CompressParameters.DEFAULT_COMPRESSION)
			}
			try {
				Files.move(temporary, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
			} catch (_: AtomicMoveNotSupportedException) {
				Files.move(temporary, target.toPath(), StandardCopyOption.REPLACE_EXISTING)
			}
		} finally {
			sourceDocuments.values.forEach { runCatching { it.close() } }
			Files.deleteIfExists(temporary)
		}
	}

	// ------------------------------------------------------------ Page viewer

	/** The window area below the title bar, in layered pane coordinates. */
	private fun overlayBounds(): Rectangle {
		val root = checkNotNull(rootPane)
		return SwingUtilities.convertRectangle(root.contentPane.parent, root.contentPane.bounds, root.layeredPane)
	}

	private fun openLightbox(pageId: Long) {
		if (lightbox != null || drag != null) return
		val layeredPane = rootPane?.layeredPane ?: return
		val box = PageLightbox(pageId)
		layeredPane.setLayer(box, JLayeredPane.MODAL_LAYER)
		layeredPane.add(box)
		box.bounds = overlayBounds()
		lightbox = box
		box.requestFocusInWindow()
		scheduleThumbnailRequests()
		requestFrames()
	}

	// ------------------------------------------------------------ Views

	private inner class OrganizerStatusBar : JPanel(MigLayout("insets 0 2 0 12, gap 6, aligny center", "[][]", "[]")) {
		private val iconLabel = JLabel()
		private val textLabel = JLabel(" ")
		private val actionsPanel = JPanel(MigLayout("insets 0, gap 0", "", "[]")).apply { isOpaque = false }
		private var busy = false
		private var spinnerAngle = 0f
		private val spinnerIcon = object : Icon {
			override fun getIconWidth() = 16

			override fun getIconHeight() = 16

			override fun paintIcon(component: Component?, graphics: Graphics, x: Int, y: Int) {
				val graphics2D = graphics.create() as Graphics2D
				try {
					graphics2D.enableQualityRendering()
					paintSpinner(graphics2D, x + 8f, y + 8f, 6f, spinnerAngle, OrganizerColors.accent)
				} finally {
					graphics2D.dispose()
				}
			}
		}

		init {
			isOpaque = false
			add(iconLabel)
			add(textLabel)
			add(actionsPanel)
		}

		fun showBusy(text: String) {
			show(text, spinnerIcon, OrganizerColors.text)
			busy = true
			requestFrames()
		}

		fun showInfo(text: String, vararg actions: Pair<String, () -> Unit>) =
			show(text, svgIcon("svg/balloonInformationGray.svg"), OrganizerColors.text, *actions)

		fun showSuccess(text: String, vararg actions: Pair<String, () -> Unit>) =
			show(text, svgIcon("svg/inspectionsOK.svg"), OrganizerColors.text, *actions)

		fun showError(text: String) = show(text, svgIcon("svg/balloonWarning.svg"), OrganizerColors.error)

		fun clear() = show(" ", null, OrganizerColors.text)

		private fun show(text: String, icon: Icon?, foreground: Color, vararg actions: Pair<String, () -> Unit>) {
			busy = false
			iconLabel.icon = icon
			textLabel.text = text
			textLabel.foreground = foreground
			textLabel.toolTipText = text.takeIf { it.length > 80 }
			actionsPanel.removeAll()
			for ((label, action) in actions) {
				actionsPanel.add {
					JButton(label).apply {
						putClientProperty("JButton.buttonType", "toolBarButton")
						putClientProperty("FlatLaf.style", "foreground: ${OrganizerColors.accent.toHex()}; font: \$semibold.font")
						isFocusable = false
						addActionListener { action() }
					}
				}
			}
			revalidate()
			repaint()
		}

		fun advance(deltaMs: Float): Boolean {
			if (!busy) return false
			spinnerAngle = (spinnerAngle + deltaMs * 0.45f) % 360f
			iconLabel.repaint()
			return true
		}
	}

	private inner class DocumentListPanel : JPanel(MigLayout("fillx, wrap 1, insets 14 14 18 14, gapy $ROW_GAP", "[grow, fill]")), Scrollable {
		private var dropBarPosition = -1

		init {
			isOpaque = true
			background = OrganizerColors.workspace
			addMouseListener(object : MouseAdapter() {
				override fun mousePressed(e: MouseEvent) {
					if (SwingUtilities.isLeftMouseButton(e) && !e.isControlDown && !e.isShiftDown) clearSelection()
				}
			})
		}

		fun setDropBarPosition(position: Int) {
			if (position == dropBarPosition) return
			dropBarPosition = position
			repaint()
		}

		override fun paint(graphics: Graphics) {
			super.paint(graphics)
			if (dropBarPosition < 0) return
			val rows = documents.mapNotNull { rowViews[it.id] }
			if (rows.isEmpty()) return
			val y = if (dropBarPosition < rows.size) rows[dropBarPosition].y - ROW_GAP / 2f else rows.last().let { it.y + it.height + ROW_GAP / 2f }
			val graphics2D = graphics.create() as Graphics2D
			try {
				graphics2D.enableQualityRendering()
				graphics2D.color = OrganizerColors.accent
				graphics2D.fill(RoundRectangle2D.Float(22f, y - 2f, width - 36f, 4f, 4f, 4f))
				graphics2D.stroke = BasicStroke(2.5f)
				graphics2D.color = OrganizerColors.workspace
				graphics2D.fill(Ellipse2D.Float(12f, y - 5f, 10f, 10f))
				graphics2D.color = OrganizerColors.accent
				graphics2D.draw(Ellipse2D.Float(12f, y - 5f, 10f, 10f))
			} finally {
				graphics2D.dispose()
			}
		}

		override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

		override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) = 28

		override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) =
			if (orientation == SwingConstants.VERTICAL) max(28, visibleRect.height - 56) else visibleRect.width

		override fun getScrollableTracksViewportWidth() = true

		override fun getScrollableTracksViewportHeight() = (parent as? JViewport)?.let { it.height > preferredSize.height } ?: false
	}

	private abstract inner class DashedDropArea : JPanel() {
		var highlighted = false
			set(value) {
				if (field == value) return
				field = value
				repaint()
			}
		private var hovered = false

		init {
			isOpaque = false
			cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
			addMouseListener(object : MouseAdapter() {
				override fun mouseClicked(e: MouseEvent) {
					if (SwingUtilities.isLeftMouseButton(e)) onClicked()
				}

				override fun mouseEntered(e: MouseEvent) {
					hovered = true
					repaint()
				}

				override fun mouseExited(e: MouseEvent) {
					hovered = false
					repaint()
				}
			})
		}

		abstract fun onClicked()

		protected abstract val arc: Float
		protected abstract val inset: Float

		override fun paintComponent(graphics: Graphics) {
			val graphics2D = graphics.create() as Graphics2D
			try {
				graphics2D.enableQualityRendering()
				val shape = RoundRectangle2D.Float(inset, inset, width - inset * 2, height - inset * 2, arc, arc)
				val accent = OrganizerColors.accent
				if (highlighted || hovered) {
					graphics2D.color = accent.withAlpha(if (highlighted) 0.12f else 0.05f)
					graphics2D.fill(shape)
				}
				graphics2D.color = if (highlighted) accent else if (hovered) blendColors(OrganizerColors.cardBorder, accent, 0.5f) else OrganizerColors.cardBorder
				graphics2D.stroke = BasicStroke(if (highlighted) 2.2f else 1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(7f, 6f), 0f)
				graphics2D.draw(shape)
			} finally {
				graphics2D.dispose()
			}
		}
	}

	private inner class EmptyStatePanel : DashedDropArea() {
		override val arc = 28f
		override val inset = 24f

		init {
			layout = MigLayout("fill, insets 40", "[center]", "[center]")
			add {
				JPanel(MigLayout("wrap 1, insets 0, gap 10", "[center]")).apply {
					isOpaque = false
					add(JLabel(svgIcon("svg/pdf.svg", 64)))
					add(JLabel("Suelta aquí PDFs o imágenes").apply { putClientProperty("FlatLaf.style", "font: 160% \$semibold.font") })
					add(
						JButtonBlue("Seleccionar archivos…", svgIcon("svg/addFile.svg", 16, Color.WHITE)).apply {
							isFocusable = false
							addActionListener { chooseFiles(null) }
						},
						"gaptop 10",
					)
				}
			}
		}

		override fun onClicked() = chooseFiles(null)
	}

	private inner class NewDocumentZone : DashedDropArea() {
		override val arc = 16f
		override val inset = 1f

		init {
			layout = MigLayout("fill, insets 0", "[center]", "[center]")
			add(
				JLabel("Suelta aquí archivos o páginas para crear un documento nuevo", svgIcon("svg/newDocument.svg"), SwingConstants.CENTER).apply {
					foreground = OrganizerColors.secondaryText
					iconTextGap = 8
				}
			)
		}

		override fun onClicked() = chooseFiles(DropSpot.NewDocument(documents.size))
	}

	private inner class DragLayer : JComponent() {
		override fun paintComponent(graphics: Graphics) {
			val activeDrag = drag ?: return
			val point = Point(activeDrag.screenPoint).also { SwingUtilities.convertPointFromScreen(it, this) }
			val graphics2D = graphics.create() as Graphics2D
			try {
				graphics2D.enableQualityRendering()
				val pickup = 1f - (1f - activeDrag.pickup).pow(3)
				when (val payload = activeDrag.payload) {
					is DragPayload.Pages -> paintPagesGhost(graphics2D, payload, point, pickup)
					is DragPayload.Document -> {
						val scale = deviceScale()
						val width = payload.snapshot.width / scale * 0.92f
						val height = payload.snapshot.height / scale * 0.92f
						val x = point.x - payload.grabOffset.x * 0.92f
						val y = point.y - payload.grabOffset.y * 0.92f
						for (layer in 4 downTo 1) {
							graphics2D.color = Color(0, 0, 0, (10 * pickup).roundToInt() * (5 - layer) / 2)
							graphics2D.fill(RoundRectangle2D.Float(x - layer * 2, y - layer * 2 + 6, width + layer * 4, height + layer * 4, 18f + layer * 4, 18f + layer * 4))
						}
						graphics2D.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.92f)
						graphics2D.drawImage(payload.snapshot, AffineTransform(width / payload.snapshot.width, 0f, 0f, height / payload.snapshot.height, x, y), null)
					}
					DragPayload.Files -> Unit
				}
			} finally {
				graphics2D.dispose()
			}
		}

		private fun paintPagesGhost(graphics: Graphics2D, payload: DragPayload.Pages, point: Point, pickup: Float) {
			val pagesById = documents.flatMap { it.pages }.associateBy { it.id }
			val pages = payload.pageIds.take(3).mapNotNull { pagesById[it] }
			if (pages.isEmpty()) return
			val boxHeight = min(zoom, 170).toFloat() * (0.9f + 0.1f * pickup)
			val boxWidth = boxHeight * 0.8f
			val centerX = point.x + boxWidth * 0.5f + 8f
			val centerY = point.y + boxHeight * 0.5f + 10f
			val tilts = listOf(0f, -7f, 6f)
			for (index in pages.indices.reversed()) {
				val page = pages[index]
				val thumbnail = thumbnailFor(page)
				paintPaper(
					graphics,
					page,
					centerX + index * 5f,
					centerY - index * 4f,
					boxWidth,
					boxHeight,
					page.rotation + tilts[index] * pickup + (if (index == 0) -2f * pickup else 0f),
					thumbnail?.first,
					1f,
					false,
					elevation = pickup,
					selected = false,
				)
			}
			if (payload.pageIds.size > 1) {
				val text = payload.pageIds.size.toString()
				graphics.font = (UIManager.getFont("semibold.font") ?: font).deriveFont(12f)
				val metrics = graphics.fontMetrics
				val diameter = max(22f, metrics.stringWidth(text) + 12f)
				val badgeX = centerX + boxWidth / 2 - diameter / 2 + 4f
				val badgeY = centerY - boxHeight / 2 - diameter / 2 + 4f
				graphics.color = OrganizerColors.accent
				graphics.fill(RoundRectangle2D.Float(badgeX, badgeY, diameter, 22f, 22f, 22f))
				graphics.color = Color.WHITE
				FlatUIUtils.drawString(this, graphics, text, (badgeX + (diameter - metrics.stringWidth(text)) / 2).roundToInt(), (badgeY + 11 + metrics.ascent / 2f - 1).roundToInt())
			}
		}
	}

	private inner class DocumentRowView(val documentId: Long) : JPanel(MigLayout("insets 1 1 1 8, gap 0, fill", "[$HEADER_WIDTH!][grow, fill]", "[grow, fill]")) {
		val strip = PageStrip(documentId)
		val stripScroll = StripScrollPane(strip)
		private val nameField = JTextField()
		private val pageCountLabel = JLabel()
		private val sourcesPanel = JPanel(MigLayout("insets 0, gap 0, wrap 1", "[grow, fill]")).apply { isOpaque = false }
		private var shownSources = emptyList<OrganizerSource>()
		private val saveButton = JButtonBlue("Guardar", svgIcon("svg/download.svg", 16, Color.WHITE)).apply {
			toolTipText = "Guardar este documento como PDF"
			isFocusable = false
			addActionListener { saveDocument(documentId) }
		}
		private val expandButton = JButton(svgIcon("svg/viewGrid.svg")).apply {
			putClientProperty("JButton.buttonType", "toolBarButton")
			isFocusable = false
			addActionListener { setExpanded(!strip.expanded) }
		}
		private val menuButton = JButton(svgIcon("svg/dots-horizontal.svg")).apply {
			toolTipText = "Más acciones"
			putClientProperty("JButton.buttonType", "toolBarButton")
			isFocusable = false
			addActionListener { showDocumentMenu(this) }
		}
		private val removeButton = JButton(svgIcon("svg/remove.svg")).apply {
			toolTipText = "Quitar documento"
			putClientProperty("JButton.buttonType", "toolBarButton")
			isFocusable = false
			addActionListener { removeDocument(documentId) }
		}
		private var dropHighlighted = false
		private var savedFlashUntil = 0L

		init {
			isOpaque = false
			nameField.apply {
				putClientProperty("FlatLaf.style", "font: +1 \$semibold.font")
				putClientProperty("JTextField.trailingComponent", JLabel(".pdf ").apply { foreground = OrganizerColors.secondaryText })
				putClientProperty("JTextField.placeholderText", "Nombre del PDF")
				toolTipText = "Nombre del PDF al guardarlo"
				dropTarget = null
				text = documentName(documentId)
				addTextChangeListener {
					documentNames[documentId] = text.trim()
					documents.firstOrNull { it.id == documentId }?.let(::updateSavedState)
				}
				addActionListener { strip.requestFocusInWindow() }
			}
			val header = JPanel(MigLayout("insets 10 10 10 6, gap 6 4, wrap 2", "[][grow, fill]", "[][][]10[]push")).apply {
				isOpaque = false
				val grip = GripHandle()
				add(grip)
				add(nameField, "wmin 0")
				add(pageCountLabel, "skip 1, wmin 0")
				add(sourcesPanel, "skip 1, wmin 0")
				add("span 2, growx") {
					JPanel(MigLayout("insets 0, gap 2", "[]4[][]push[]", "[]")).apply {
						isOpaque = false
						add(saveButton)
						add(expandButton)
						add(menuButton)
						add(removeButton)
					}
				}
				listOf(this, grip, pageCountLabel, sourcesPanel).forEach(::installDocumentDragSource)
			}
			pageCountLabel.foreground = OrganizerColors.secondaryText
			add(header, "grow")
			add(stripScroll, "grow, gapbottom 2")
			updateExpandButton()
		}

		fun update(document: OrganizerDocument) {
			strip.setPages(document.pages)
			updateExpandButton()
			if (!nameField.hasFocus() && nameField.text != documentName(documentId))
				nameField.text = documentName(documentId)
			updateSavedState(document)
			val documentSources = document.pages.map { it.source }.filter { it.kind != OrganizerSourceKind.BLANK }.distinct()
			if (documentSources != shownSources) {
				shownSources = documentSources
				sourcesPanel.removeAll()
				for (source in documentSources.take(3)) {
					sourcesPanel.add(
						JLabel(source.displayName, DotIcon(source.color), SwingConstants.LEADING).apply {
							foreground = OrganizerColors.secondaryText
							iconTextGap = 5
						},
						"wmin 0",
					)
				}
				if (documentSources.size > 3)
					sourcesPanel.add(JLabel("y ${documentSources.size - 3} más").apply { foreground = OrganizerColors.secondaryText })
				sourcesPanel.toolTipText = "<html>" + documentSources.joinToString("<br>") { "<font color='${it.color.toHex()}'>●</font> ${it.displayName.escapeHtml()}" }
				sourcesPanel.revalidate()
			}
		}

		private fun updateSavedState(document: OrganizerDocument) {
			val unsaved = isUnsaved(document)
			pageCountLabel.text = pagesText(document.pages.size) + if (unsaved) "  ·  sin guardar" else ""
			pageCountLabel.icon = if (unsaved) DotIcon(OrganizerColors.accent, 7) else null
		}

		fun setDropHighlighted(value: Boolean) {
			if (dropHighlighted == value) return
			dropHighlighted = value
			repaint()
		}

		fun flashSaved() {
			savedFlashUntil = System.currentTimeMillis() + 1600
			saveButton.icon = svgIcon("svg/check.svg", 16, Color.WHITE)
			saveButton.text = "Guardado"
			Timer(1600) {
				if (System.currentTimeMillis() >= savedFlashUntil) {
					saveButton.icon = svgIcon("svg/download.svg", 16, Color.WHITE)
					saveButton.text = "Guardar"
				}
			}.apply { isRepeats = false }.start()
		}

		private fun setExpanded(expanded: Boolean) {
			strip.setExpanded(expanded)
			updateExpandButton()
		}

		private fun updateExpandButton() {
			expandButton.icon = svgIcon(if (strip.expanded) "svg/viewRow.svg" else "svg/viewGrid.svg")
			expandButton.toolTipText = if (strip.expanded) "Ver las páginas en una fila" else "Ver todas las páginas"
		}

		private fun installDocumentDragSource(component: JComponent) {
			val listener = object : MouseAdapter() {
				private var pressPoint: Point? = null
				private var dragStarted = false

				override fun mousePressed(e: MouseEvent) {
					pressPoint = if (SwingUtilities.isLeftMouseButton(e)) e.locationOnScreen else null
					dragStarted = false
				}

				override fun mouseDragged(e: MouseEvent) {
					val start = pressPoint ?: return
					if (drag != null) {
						updateDrag(e.locationOnScreen)
						return
					}
					// Escape cancelled the drag. Nothing happens until the mouse button is released.
					if (dragStarted) return
					if (start.distance(e.locationOnScreen) >= DRAG_THRESHOLD) {
						beginDocumentDrag(this@DocumentRowView, start)
						dragStarted = true
					}
				}

				override fun mouseReleased(e: MouseEvent) {
					pressPoint = null
					if (drag != null) finishDrag(commit = true)
				}
			}
			component.addMouseListener(listener)
			component.addMouseMotionListener(listener)
		}

		private fun showDocumentMenu(invoker: JComponent) {
			val index = documents.indexOfFirst { it.id == documentId }
			val document = documents.getOrNull(index) ?: return
			JPopupMenu().apply {
				add(CustomMenuItem("Abrir en el visor de PDF", svgIcon("svg/open-in-new.svg")) { openInViewer(documentId) })
				addSeparator()
				add(CustomMenuItem("Seleccionar todas las páginas", svgIcon("svg/check.svg")) { selectDocumentPages(documentId) })
				add(CustomMenuItem("Invertir el orden de las páginas") { reverseDocument(documentId) })
				add(CustomMenuItem("Duplicar documento", svgIcon("svg/duplicate.svg")) { duplicateDocument(documentId) })
				addSeparator()
				add(CustomMenuItem("Dividir en un PDF por página", svgIcon("svg/menu-cut.svg")) { splitDocumentEvery(documentId, 1) }.apply { isEnabled = document.pages.size > 1 })
				add(CustomMenuItem("Dividir cada N páginas…", svgIcon("svg/menu-cut.svg")) { askSplitEvery(documentId) }.apply { isEnabled = document.pages.size > 1 })
				add(CustomMenuItem("Unir con el documento siguiente", svgIcon("svg/addList.svg")) { mergeWithNext(documentId) }.apply { isEnabled = index < documents.lastIndex })
				addSeparator()
				add(CustomMenuItem("Quitar documento", svgIcon("svg/trash.svg")) { removeDocument(documentId) })
			}.show(invoker, 0, invoker.height)
		}

		override fun paint(graphics: Graphics) {
			if ((drag?.payload as? DragPayload.Document)?.documentId != documentId)
				return super.paint(graphics)
			val faded = graphics.create() as Graphics2D
			try {
				faded.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.3f)
				super.paint(faded)
			} finally {
				faded.dispose()
			}
		}

		override fun paintComponent(graphics: Graphics) {
			val graphics2D = graphics.create() as Graphics2D
			try {
				graphics2D.enableQualityRendering()
				val shape = RoundRectangle2D.Float(0.5f, 0.5f, width - 1f, height - 1f, 16f, 16f)
				graphics2D.color = OrganizerColors.card
				graphics2D.fill(shape)
				graphics2D.color = if (dropHighlighted) OrganizerColors.accent else OrganizerColors.cardBorder
				graphics2D.stroke = BasicStroke(if (dropHighlighted) 2f else 1f)
				graphics2D.draw(shape)
				graphics2D.color = OrganizerColors.cardBorder.withAlpha(0.7f)
				graphics2D.stroke = BasicStroke(1f)
				graphics2D.draw(java.awt.geom.Line2D.Float(HEADER_WIDTH + 0.5f, 12f, HEADER_WIDTH + 0.5f, height - 12f))
			} finally {
				graphics2D.dispose()
			}
		}
	}

	private inner class StripScrollPane(val strip: PageStrip) : JScrollPane(strip, VERTICAL_SCROLLBAR_NEVER, HORIZONTAL_SCROLLBAR_AS_NEEDED) {
		private var barShown = false

		init {
			border = null
			isOpaque = false
			viewport.isOpaque = false
			horizontalScrollBar.unitIncrement = 48
			horizontalScrollBar.isOpaque = false
			horizontalScrollBar.putClientProperty("FlatLaf.style", "width: 9; thumbArc: 999; thumbInsets: 1,2,1,2; trackArc: 999")
			viewport.addChangeListener { scheduleThumbnailRequests() }
			viewport.addComponentListener(object : ComponentAdapter() {
				override fun componentResized(e: ComponentEvent?) {
					strip.onViewportResized()
					if (needsBar() != barShown) strip.relayoutRow()
				}
			})
		}

		private fun needsBar() = !strip.expanded && viewport.width > 0 && strip.preferredSize.width > viewport.width

		override fun getPreferredSize(): Dimension {
			barShown = needsBar()
			val barHeight = if (barShown) horizontalScrollBar.preferredSize.height else 0
			return Dimension(100, strip.preferredSize.height + barHeight)
		}

		override fun getMinimumSize(): Dimension = Dimension(100, preferredSize.height)

		override fun processMouseWheelEvent(e: MouseWheelEvent) {
			when {
				e.isControlDown -> {
					zoomBy(e.preciseWheelRotation)
					e.consume()
				}
				e.isShiftDown && !strip.expanded -> super.processMouseWheelEvent(e)
				else -> listScrollPane.dispatchEvent(SwingUtilities.convertMouseEvent(this, e, listScrollPane))
			}
		}
	}

	/**
	 * Paints every page of a document. Only the pages inside the clip are painted, and only the visible ones are rendered.
	 * Cells move towards their target slot on every frame, so reorders, drops and rotations animate by themselves.
	 */
	private inner class PageStrip(val documentId: Long) : JComponent(), Scrollable {
		var pages = emptyList<OrganizerPage>()
			private set
		var expanded = false
			private set
		var clearSpawnHintsAfterSync = false
		private val cells = HashMap<Long, CellState>()
		private val spawnHints = HashMap<Long, java.awt.geom.Point2D.Float>()
		private var displayHeight = -1f
		private var dropIndex = -1
		private var caretIndex = -1
		private var caretAlpha = 0f
		private var hover = StripHit(StripPart.NONE, -1)
		private var hoverGap = -1
		private var hoverAlpha = 0f
		private var marquee: Rectangle? = null
		private var press: StripPress? = null
		private var firstSync = true

		private inner class StripPress(val hit: StripHit, val point: Point, val selectionBefore: Set<Long>) {
			var dragged = false
		}

		private val thumbWidth get() = thumbnailBoxWidth()
		private val thumbHeight get() = zoom
		private val cellHeight get() = thumbHeight + LABEL_HEIGHT
		private val stepX get() = thumbWidth + CELL_GAP
		private val stepY get() = cellHeight + GRID_ROW_GAP

		init {
			isOpaque = false
			isFocusable = true
			ToolTipManager.sharedInstance().registerComponent(this)
			val mouse = object : MouseAdapter() {
				override fun mousePressed(e: MouseEvent) = onPressed(e)

				override fun mouseDragged(e: MouseEvent) = onDragged(e)

				override fun mouseReleased(e: MouseEvent) = onReleased(e)

				override fun mouseMoved(e: MouseEvent) = updateHover(e.point)

				override fun mouseExited(e: MouseEvent) {
					if (press == null) updateHover(null)
				}

				override fun mouseClicked(e: MouseEvent) {
					if (SwingUtilities.isLeftMouseButton(e) && e.clickCount == 2) {
						val hit = hitTest(e.point)
						if (hit.part == StripPart.PAGE) pages.getOrNull(hit.index)?.let { openLightbox(it.id) }
					}
				}
			}
			addMouseListener(mouse)
			addMouseMotionListener(mouse)
			displayHeight = contentHeight().toFloat()
		}

		// -------------------------------------------------------- Layout

		private fun layoutWidth(): Int = (parent as? JViewport)?.width?.takeIf { it > 0 } ?: width

		fun columns(): Int = if (!expanded) Int.MAX_VALUE else max(1, (layoutWidth() - STRIP_PADDING * 2 + CELL_GAP) / stepX)

		private fun slotOrigin(index: Int, columns: Int): Point {
			val column = if (expanded) index % columns else index
			val row = if (expanded) index / columns else 0
			return Point(STRIP_PADDING + column * stepX, STRIP_PADDING + row * stepY)
		}

		private fun contentWidth() = STRIP_PADDING * 2 + (pages.size + 1) * stepX - CELL_GAP

		private fun contentHeight(): Int {
			if (!expanded) return STRIP_PADDING * 2 + cellHeight
			val rows = ceil((pages.size + 1) / columns().toFloat()).toInt()
			return STRIP_PADDING * 2 + rows * stepY - GRID_ROW_GAP
		}

		/** Vertical offset that centers a single row of pages when the row is taller than the strip. */
		private fun contentOffsetY(): Int = if (expanded) 0 else max(0, (height - contentHeight()) / 2)

		private fun toContent(point: Point) = Point(point.x, point.y - contentOffsetY())

		private fun partingOffset(index: Int, columns: Int): Float {
			if (dropIndex < 0 || pages.isEmpty()) return 0f
			val caretRow = if (expanded) min(dropIndex, pages.size - 1) / columns else 0
			if (expanded && index / columns != caretRow) return 0f
			if (expanded && dropIndex % columns == 0 && index < dropIndex) return 0f
			return when (index - dropIndex) {
				-2 -> -PARTING_OFFSET / 2
				-1 -> -PARTING_OFFSET
				0 -> PARTING_OFFSET
				1 -> PARTING_OFFSET / 2
				else -> 0f
			}
		}

		fun pageIndicesIn(area: Rectangle): IntRange {
			if (pages.isEmpty()) return IntRange.EMPTY
			val offsetY = contentOffsetY()
			if (!expanded) {
				val first = ((area.x - STRIP_PADDING) / stepX).coerceIn(0, pages.size - 1)
				val last = ((area.x + area.width - STRIP_PADDING) / stepX).coerceIn(0, pages.size - 1)
				return first..last
			}
			val columns = columns()
			val firstRow = max(0, (area.y - offsetY - STRIP_PADDING) / stepY)
			val lastRow = max(0, (area.y + area.height - offsetY - STRIP_PADDING) / stepY)
			return (firstRow * columns).coerceIn(0, pages.size - 1)..((lastRow + 1) * columns - 1).coerceIn(0, pages.size - 1)
		}

		fun insertionIndexAt(point: Point): Int {
			val content = toContent(point)
			val column = ((content.x - STRIP_PADDING + CELL_GAP / 2f) / stepX).roundToInt()
			if (!expanded) return column.coerceIn(0, pages.size)
			val columns = columns()
			val row = floor((content.y - STRIP_PADDING + GRID_ROW_GAP / 2f) / stepY).toInt().coerceAtLeast(0)
			return (row * columns + column.coerceIn(0, columns)).coerceIn(0, pages.size)
		}

		private fun paperBox(origin: Point) = Rectangle2D.Float(
			origin.x + PAPER_INSET.toFloat(),
			origin.y + PAPER_INSET.toFloat(),
			(thumbWidth - PAPER_INSET * 2).toFloat(),
			(thumbHeight - PAPER_INSET * 2).toFloat(),
		)

		private fun targetPaperBounds(index: Int, columns: Int): Rectangle2D.Float {
			val page = pages[index]
			val box = paperBox(slotOrigin(index, columns))
			val angle = cells[page.id]?.targetAngle ?: page.rotation.toFloat()
			return fittedPaperBounds(page.size, angle, box.centerX.toFloat(), box.centerY.toFloat(), box.width, box.height)
		}

		private fun controlRects(index: Int, columns: Int): List<Pair<StripPart, Rectangle2D.Float>> {
			val bounds = targetPaperBounds(index, columns)
			val size = 24f
			val gap = 2f
			val inset = 6f
			val parts = listOf(StripPart.DELETE, StripPart.ROTATE_RIGHT, StripPart.ROTATE_LEFT, StripPart.PREVIEW)
			val fitting = ((bounds.width - inset * 2 + gap) / (size + gap)).toInt().coerceIn(0, parts.size)
			return parts.take(fitting).mapIndexed { position, part ->
				part to Rectangle2D.Float(bounds.x + bounds.width - inset - (position + 1) * size - position * gap, bounds.y + inset, size, size)
			}
		}

		private fun slotIndexAt(content: Point, columns: Int): Int {
			val relativeX = content.x - STRIP_PADDING
			val relativeY = content.y - STRIP_PADDING
			if (relativeX < 0 || relativeY < 0) return -1
			val column = relativeX / stepX
			val row = if (expanded) relativeY / stepY else 0
			if (relativeX - column * stepX >= thumbWidth || relativeY - row * stepY >= cellHeight) return -1
			if (expanded && column >= columns) return -1
			val index = if (expanded) row * columns + column else column
			return if (index in 0..pages.size) index else -1
		}

		private fun gapAt(content: Point, columns: Int): Int {
			if (pages.size < 2) return -1
			val row = if (expanded) floor((content.y - STRIP_PADDING) / stepY.toFloat()).toInt() else 0
			if (row < 0) return -1
			val rowTop = STRIP_PADDING + row * stepY
			if (content.y < rowTop || content.y > rowTop + thumbHeight) return -1
			val column = ((content.x - STRIP_PADDING + CELL_GAP / 2f) / stepX).roundToInt()
			val gapCenter = STRIP_PADDING + column * stepX - CELL_GAP / 2f
			if (abs(content.x - gapCenter) > CELL_GAP / 2f + 3) return -1
			if (expanded && column !in 1 until columns) return -1
			val index = if (expanded) row * columns + column else column
			return if (index in 1 until pages.size) index else -1
		}

		private fun splitButtonRect(index: Int, columns: Int): Rectangle2D.Float {
			val origin = slotOrigin(index, columns)
			val centerX = origin.x - CELL_GAP / 2f
			val centerY = origin.y + thumbHeight / 2f
			return Rectangle2D.Float(centerX - 13f, centerY - 13f, 26f, 26f)
		}

		fun hitTest(point: Point?): StripHit {
			if (point == null) return StripHit(StripPart.NONE, -1)
			val content = toContent(point)
			val columns = columns()
			val index = slotIndexAt(content, columns)
			if (index == pages.size) {
				val origin = slotOrigin(index, columns)
				return if (Rectangle(origin.x, origin.y, thumbWidth, thumbHeight).contains(content)) StripHit(StripPart.ADD, index) else StripHit(StripPart.NONE, -1)
			}
			if (index in pages.indices) {
				if (index == hover.index && drag == null)
					controlRects(index, columns).firstOrNull { it.second.contains(content) }?.let { return StripHit(it.first, index) }
				return StripHit(StripPart.PAGE, index)
			}
			val gap = gapAt(content, columns)
			if (gap > 0 && splitButtonRect(gap, columns).contains(content)) return StripHit(StripPart.SPLIT, gap)
			return StripHit(StripPart.NONE, -1)
		}

		// -------------------------------------------------------- State

		fun setPages(newPages: List<OrganizerPage>) {
			if (firstSync) expanded = newPages.any { it.source.kind == OrganizerSourceKind.PDF }
			val animate = !firstSync
			firstSync = false
			pages = newPages
			val ids = newPages.mapTo(HashSet()) { it.id }
			cells.keys.retainAll(ids)
			val columns = columns()
			newPages.forEachIndexed { index, page ->
				val target = slotOrigin(index, columns)
				val hint = spawnHints.remove(page.id)
				val angle = page.rotation.toFloat()
				val existing = cells[page.id]
				when {
					existing == null && !animate -> cells[page.id] = CellState(target.x.toFloat(), target.y.toFloat(), 1f, 1f, angle, angle)
					existing == null && hint != null -> cells[page.id] = CellState(hint.x, hint.y, 0.7f, 0.92f, angle, angle)
					existing == null -> cells[page.id] = CellState(target.x.toFloat(), target.y.toFloat(), 0f, 0.86f, angle, angle, delayMs = min(index * 14f, 260f))
					else -> {
						if (hint != null) {
							existing.x = hint.x
							existing.y = hint.y
							existing.scale = 0.92f
						}
						val shownRotation = Math.floorMod(existing.targetAngle.roundToInt(), 360)
						if (shownRotation != page.rotation) {
							val delta = Math.floorMod(page.rotation - shownRotation + 180, 360) - 180
							existing.targetAngle += delta
						}
					}
				}
			}
			spawnHints.clear()
			if (hover.index >= pages.size + 1) clearHover()
			relayoutRow()
			repaint()
			requestFrames()
		}

		fun addSpawnHints(pageIds: Set<Long>, screenPoint: Point) {
			val point = Point(screenPoint).also { SwingUtilities.convertPointFromScreen(it, this) }
			val content = toContent(point)
			pageIds.forEachIndexed { index, id ->
				spawnHints[id] = java.awt.geom.Point2D.Float(content.x + 8f + index * 5f, content.y + 10f - index * 4f)
			}
		}

		fun clearSpawnHints() {
			spawnHints.clear()
			clearSpawnHintsAfterSync = false
		}

		fun setExpanded(value: Boolean) {
			if (expanded == value) return
			expanded = value
			(parent as? JViewport)?.viewPosition = Point(0, 0)
			relayoutRow()
			scheduleThumbnailRequests()
			requestFrames()
		}

		/** The strip's scroll pane is a validate root, so a new strip size must also invalidate the row around it. */
		fun relayoutRow() {
			invalidate()
			(SwingUtilities.getAncestorOfClass(DocumentRowView::class.java, this) as? JComponent)?.revalidate()
		}

		fun onZoomChanged() {
			val columns = columns()
			pages.forEachIndexed { index, page ->
				val target = slotOrigin(index, columns)
				cells[page.id]?.let {
					it.x = target.x.toFloat()
					it.y = target.y.toFloat()
				}
			}
			displayHeight = contentHeight().toFloat()
			relayoutRow()
			repaint()
		}

		fun onViewportResized() {
			if (!expanded) return
			relayoutRow()
			requestFrames()
			scheduleThumbnailRequests()
		}

		fun setDropIndex(index: Int) {
			if (index == dropIndex) return
			dropIndex = index
			if (index >= 0) caretIndex = index
			requestFrames()
		}

		fun clearHover() {
			hover = StripHit(StripPart.NONE, -1)
			hoverGap = -1
			cursor = Cursor.getDefaultCursor()
			repaint()
		}

		fun scrollToPage(index: Int) {
			if (pages.isEmpty()) return
			val origin = slotOrigin(index.coerceIn(0, pages.size), columns())
			scrollRectToVisible(Rectangle(origin.x - CELL_GAP, origin.y + contentOffsetY() - 6, thumbWidth + CELL_GAP * 2, cellHeight + 12))
		}

		fun advanceAnimation(deltaMs: Float): Boolean {
			var moving = false
			val columns = columns()
			val factor = 1f - exp(-deltaMs / POSITION_TAU_MS)
			val angleFactor = 1f - exp(-deltaMs / 45f)
			pages.forEachIndexed { index, page ->
				val cell = cells[page.id] ?: return@forEachIndexed
				if (cell.delayMs > 0f) {
					cell.delayMs -= deltaMs
					moving = true
					return@forEachIndexed
				}
				val target = slotOrigin(index, columns)
				val targetX = target.x + partingOffset(index, columns)
				val targetY = target.y.toFloat()
				if (cell.x != targetX || cell.y != targetY) {
					cell.x = approach(cell.x, targetX, factor)
					cell.y = approach(cell.y, targetY, factor)
					moving = true
				}
				if (cell.alpha < 1f) {
					cell.alpha = min(1f, cell.alpha + deltaMs / 170f)
					moving = true
				}
				if (cell.scale < 1f) {
					cell.scale = approach(cell.scale, 1f, factor, 0.002f)
					moving = true
				}
				if (cell.angle != cell.targetAngle) {
					cell.angle = approach(cell.angle, cell.targetAngle, angleFactor, 0.25f)
					moving = true
				}
			}
			val hoverTarget = if (hover.part != StripPart.NONE && hover.index in pages.indices && drag == null) 1f else 0f
			if (hoverAlpha != hoverTarget) {
				hoverAlpha = if (hoverTarget > hoverAlpha) min(hoverTarget, hoverAlpha + deltaMs / 110f) else max(hoverTarget, hoverAlpha - deltaMs / 110f)
				moving = true
			}
			val caretTarget = if (dropIndex >= 0) 1f else 0f
			if (caretAlpha != caretTarget) {
				caretAlpha = if (caretTarget > caretAlpha) min(1f, caretAlpha + deltaMs / 90f) else max(0f, caretAlpha - deltaMs / 120f)
				moving = true
			}
			val targetHeight = contentHeight().toFloat()
			if (displayHeight != targetHeight) {
				displayHeight = approach(displayHeight, targetHeight, factor, 0.6f)
				relayoutRow()
				scheduleThumbnailRequests()
				moving = true
			}
			if (moving) repaint()
			return moving
		}

		// -------------------------------------------------------- Input

		private fun onPressed(e: MouseEvent) {
			requestFocusInWindow()
			val hit = hitTest(e.point)
			press = StripPress(hit, e.point, selection.toSet())
			if (e.isPopupTrigger) {
				press = null
				showContextMenu(e, hit)
				return
			}
			val page = pages.getOrNull(hit.index)?.takeIf { hit.part == StripPart.PAGE }
			if (SwingUtilities.isRightMouseButton(e)) {
				if (page != null && page.id !in selection) selectOnly(page.id)
				return
			}
			if (!SwingUtilities.isLeftMouseButton(e) || page == null) return
			when {
				e.isShiftDown -> selectRangeTo(documentId, hit.index, additive = e.isControlDown)
				e.isControlDown -> Unit
				page.id !in selection -> selectOnly(page.id)
			}
		}

		private fun onDragged(e: MouseEvent) {
			val state = press ?: return
			if (!SwingUtilities.isLeftMouseButton(e)) return
			if (drag != null) {
				updateDrag(e.locationOnScreen)
				return
			}
			// Escape cancelled the drag. Nothing happens until the mouse button is released.
			if (state.dragged && state.hit.part == StripPart.PAGE) return
			if (!state.dragged && state.point.distance(e.point) < DRAG_THRESHOLD) return
			state.dragged = true
			when (state.hit.part) {
				StripPart.PAGE -> pages.getOrNull(state.hit.index)?.let { page ->
					val origin = Point(state.point).also { SwingUtilities.convertPointToScreen(it, this) }
					beginPagesDrag(page, origin)
					updateDrag(e.locationOnScreen)
				}
				StripPart.NONE -> updateMarquee(state, e)
				else -> Unit
			}
		}

		private fun onReleased(e: MouseEvent) {
			val state = press
			press = null
			if (e.isPopupTrigger) {
				showContextMenu(e, hitTest(e.point))
				return
			}
			if (state == null || !SwingUtilities.isLeftMouseButton(e)) return
			if (drag != null) {
				finishDrag(commit = true)
				return
			}
			if (marquee != null) {
				marquee = null
				repaint()
				return
			}
			if (state.dragged) return
			val hit = hitTest(e.point)
			if (hit != state.hit) return
			val page = pages.getOrNull(hit.index)
			when (hit.part) {
				StripPart.PAGE -> if (page != null) when {
					e.isControlDown && !e.isShiftDown -> toggleSelection(page.id)
					!e.isShiftDown && !e.isControlDown -> selectOnly(page.id)
				}
				StripPart.PREVIEW -> page?.let { openLightbox(it.id) }
				StripPart.ROTATE_LEFT -> page?.let { rotatePages(setOf(it.id), -90) }
				StripPart.ROTATE_RIGHT -> page?.let { rotatePages(setOf(it.id), 90) }
				StripPart.DELETE -> page?.let { deletePages(setOf(it.id)) }
				StripPart.SPLIT -> splitDocumentBefore(documentId, hit.index)
				StripPart.ADD -> chooseFiles(DropSpot.IntoDocument(documentId, pages.size))
				StripPart.NONE -> if (!e.isControlDown && !e.isShiftDown) clearSelection()
			}
			updateHover(e.point)
		}

		private fun updateMarquee(state: StripPress, e: MouseEvent) {
			val start = toContent(state.point)
			val end = toContent(e.point)
			val area = Rectangle(min(start.x, end.x), min(start.y, end.y), abs(start.x - end.x), abs(start.y - end.y))
			marquee = area
			val columns = columns()
			val inside = pages.filterIndexed { index, _ ->
				val origin = slotOrigin(index, columns)
				area.intersects(Rectangle(origin.x, origin.y, thumbWidth, cellHeight))
			}.map { it.id }
			val additive = e.isControlDown || e.isShiftDown
			setSelection(if (additive) state.selectionBefore + inside else inside)
			scrollRectToVisible(Rectangle(e.x - 20, e.y - 20, 40, 40))
			repaint()
		}

		private fun updateHover(point: Point?) {
			if (drag != null) return
			val hit = hitTest(point)
			val gap = point?.let { gapAt(toContent(it), columns()) } ?: -1
			if (hit.index != hover.index || (hit.part == StripPart.NONE) != (hover.part == StripPart.NONE)) {
				if (hit.part == StripPart.NONE || hit.part == StripPart.SPLIT || hit.part == StripPart.ADD) Unit else hoverAlpha = 0f
			}
			if (hit == hover && gap == hoverGap) return
			hover = hit
			hoverGap = gap
			cursor = when (hit.part) {
				StripPart.PREVIEW, StripPart.ROTATE_LEFT, StripPart.ROTATE_RIGHT, StripPart.DELETE, StripPart.SPLIT, StripPart.ADD ->
					Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
				else -> Cursor.getDefaultCursor()
			}
			repaint()
			requestFrames()
		}

		private fun showContextMenu(e: MouseEvent, hit: StripHit) {
			if (hit.part == StripPart.NONE || hit.part == StripPart.ADD || hit.part == StripPart.SPLIT) return
			val page = pages.getOrNull(hit.index) ?: return
			if (page.id !in selection) selectOnly(page.id)
			val count = selection.size
			JPopupMenu().apply {
				add(CustomMenuItem("Ver página", svgIcon("svg/preview.svg")) { openLightbox(page.id) }.apply { accelerator = KeyStroke.getKeyStroke("SPACE") })
				addSeparator()
				add(CustomMenuItem("Girar a la izquierda", svgIcon("svg/rotateLeft.svg")) { rotateSelection(-90) }.apply { accelerator = KeyStroke.getKeyStroke("ctrl shift R") })
				add(CustomMenuItem("Girar a la derecha", svgIcon("svg/rotateRight.svg")) { rotateSelection(90) }.apply { accelerator = KeyStroke.getKeyStroke("ctrl R") })
				add(CustomMenuItem("Girar 180°") { rotateSelection(180) })
				if (orderedSelectedPages().any { it.source.kind == OrganizerSourceKind.IMAGE })
					add(CustomMenuItem("Margen de fotos…", svgIcon("svg/imageGutter.svg")) { askPhotoMargin() })
				addSeparator()
				add(CustomMenuItem(if (count == 1) "Duplicar" else "Duplicar $count páginas", svgIcon("svg/duplicate.svg")) { duplicateSelection() }.apply { accelerator = KeyStroke.getKeyStroke("ctrl D") })
				add(CustomMenuItem("Insertar página en blanco detrás", svgIcon("svg/blankPage.svg")) { insertBlankPageAfter(page.id) })
				add(CustomMenuItem("Mover a un documento nuevo", svgIcon("svg/newDocument.svg")) { extractSelection() })
				if (hit.index > 0)
					add(CustomMenuItem("Dividir el documento aquí", svgIcon("svg/menu-cut.svg")) { splitDocumentBefore(documentId, hit.index) })
				addSeparator()
				add(CustomMenuItem(if (count == 1) "Eliminar" else "Eliminar $count páginas", svgIcon("svg/trash.svg")) { deleteSelection() }.apply { accelerator = KeyStroke.getKeyStroke("DELETE") })
			}.show(this, e.x, e.y)
		}

		override fun getToolTipText(e: MouseEvent): String? {
			val hit = hitTest(e.point)
			return when (hit.part) {
				StripPart.PAGE -> pages.getOrNull(hit.index)?.let { page ->
					buildString {
						append("<html><b>Página ${hit.index + 1}</b><br>")
						when (page.source.kind) {
							OrganizerSourceKind.PDF -> append("${page.source.displayName.escapeHtml()} · página ${page.pageIndex + 1} de ${page.source.pageSizes.size}")
							OrganizerSourceKind.IMAGE -> append("Imagen ${page.source.displayName.escapeHtml()}")
							OrganizerSourceKind.BLANK -> append("Página en blanco")
						}
						append("<br>${page.size.rotated(page.rotation).description}")
						if (page.rotation != 0) append("<br>Girada ${page.rotation}°")
					}
				}
				StripPart.PREVIEW -> "Ver página (Espacio)"
				StripPart.ROTATE_LEFT -> "Girar a la izquierda"
				StripPart.ROTATE_RIGHT -> "Girar a la derecha"
				StripPart.DELETE -> "Eliminar página"
				StripPart.SPLIT -> "Dividir el documento aquí"
				StripPart.ADD -> "Añadir archivos al final"
				StripPart.NONE -> null
			}
		}

		// -------------------------------------------------------- Painting

		override fun paintComponent(graphics: Graphics) {
			val graphics2D = graphics.create() as Graphics2D
			try {
				graphics2D.enableQualityRendering()
				graphics2D.translate(0, contentOffsetY())
				val clip = graphics2D.clipBounds ?: Rectangle(0, 0, width, height)
				val columns = columns()
				val area = Rectangle(clip.x - stepX, clip.y - stepY, clip.width + stepX * 2, clip.height + stepY * 2)
				val dragged = draggedPageIds()
				val multipleSources = pages.asSequence().map { it.source }.filter { it.kind != OrganizerSourceKind.BLANK }.distinct().take(2).count() > 1
				for (index in pageIndicesIn(Rectangle(area.x, area.y + contentOffsetY(), area.width, area.height)))
					paintCell(graphics2D, index, columns, dragged, multipleSources)
				paintAddSlot(graphics2D, columns)
				paintSplitAffordance(graphics2D, columns)
				paintCaret(graphics2D, columns)
				marquee?.let { area ->
					graphics2D.color = OrganizerColors.accent.withAlpha(0.12f)
					graphics2D.fill(area)
					graphics2D.color = OrganizerColors.accent.withAlpha(0.7f)
					graphics2D.stroke = BasicStroke(1f)
					graphics2D.draw(area)
				}
			} finally {
				graphics2D.dispose()
			}
		}

		private fun paintCell(graphics: Graphics2D, index: Int, columns: Int, dragged: Set<Long>, multipleSources: Boolean) {
			val page = pages[index]
			val cell = cells[page.id] ?: return
			if (cell.delayMs > 0f) return
			val selected = page.id in selection
			val hovered = index == hover.index && hover.part != StripPart.NONE && hover.part != StripPart.SPLIT && drag == null
			val alpha = cell.alpha * (if (page.id in dragged) 0.28f else 1f)
			val composite = graphics.composite
			if (alpha < 1f) graphics.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha.coerceIn(0f, 1f))

			val scale = cell.scale
			val boxWidth = (thumbWidth - PAPER_INSET * 2) * scale
			val boxHeight = (thumbHeight - PAPER_INSET * 2) * scale
			val centerX = cell.x + thumbWidth / 2f
			val centerY = cell.y + thumbHeight / 2f - (if (hovered) hoverAlpha * 2f else 0f)

			if (selected || hovered) {
				graphics.color = if (selected) OrganizerColors.accent.withAlpha(0.13f) else Color(0, 0, 0, (10 * hoverAlpha).roundToInt())
				graphics.fill(RoundRectangle2D.Float(cell.x - 6f, cell.y - 5f, thumbWidth + 12f, cellHeight + 6f, 14f, 14f))
			}

			val thumbnail = thumbnailFor(page)
			val bounds = paperPaint(graphics, page, centerX, centerY, boxWidth, boxHeight, cell.angle, thumbnail, hovered, selected)
			if (selected)
				paintCheckBadge(graphics, bounds.x + 1f, bounds.y + 1f, 18f)

			paintLabel(graphics, page, index, cell, multipleSources)

			if (hovered && hoverAlpha > 0f)
				paintControls(graphics, index, columns)
			graphics.composite = composite
		}

		private fun paperPaint(
			graphics: Graphics2D,
			page: OrganizerPage,
			centerX: Float,
			centerY: Float,
			boxWidth: Float,
			boxHeight: Float,
			angle: Float,
			thumbnail: Pair<BufferedImage, Float>?,
			hovered: Boolean,
			selected: Boolean,
		) = paintPaper(
			graphics,
			page,
			centerX,
			centerY,
			boxWidth,
			boxHeight,
			angle,
			thumbnail?.first,
			thumbnail?.second ?: 1f,
			renderFailed(page),
			elevation = if (hovered) hoverAlpha * 0.6f else 0f,
			selected = selected,
		)

		private fun paintLabel(graphics: Graphics2D, page: OrganizerPage, index: Int, cell: CellState, multipleSources: Boolean) {
			val labelFont = UIManager.getFont("semibold.font") ?: font.deriveFont(Font.BOLD)
			graphics.font = labelFont.deriveFont(12f)
			val metrics = graphics.fontMetrics
			val number = (index + 1).toString()
			val numberWidth = metrics.stringWidth(number)
			val centerX = cell.x + thumbWidth / 2f
			val baseline = cell.y + thumbHeight + (LABEL_HEIGHT + metrics.ascent - metrics.descent) / 2f
			val numberX = (centerX - numberWidth / 2f).roundToInt()
			graphics.color = if (page.id in selection) OrganizerColors.accent else OrganizerColors.text
			FlatUIUtils.drawString(this, graphics, number, numberX, baseline.roundToInt())
			if (multipleSources && page.source.kind != OrganizerSourceKind.BLANK) {
				graphics.color = page.source.color
				graphics.fill(Ellipse2D.Float(centerX - numberWidth / 2f - 12f, baseline - metrics.ascent / 2f - 3f, 7f, 7f))
			}
			if (thumbWidth >= 96) {
				val format = page.size.rotated(page.rotation).formatName
				graphics.font = font.deriveFont(10.5f)
				graphics.color = OrganizerColors.secondaryText
				val formatWidth = graphics.fontMetrics.stringWidth(format)
				val formatX = (cell.x + thumbWidth - formatWidth - 4).roundToInt()
				// Custom paper sizes can be too wide and paint over the page number. The tooltip always has the full size.
				if (formatX >= numberX + numberWidth + 8)
					FlatUIUtils.drawString(this, graphics, format, formatX, baseline.roundToInt())
			}
		}

		private fun paintControls(graphics: Graphics2D, index: Int, columns: Int) {
			val rects = controlRects(index, columns)
			if (rects.isEmpty()) return
			val alpha = hoverAlpha
			val composite = graphics.composite
			graphics.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, alpha)
			val left = rects.minOf { it.second.x } - 2f
			val right = rects.maxOf { it.second.x + it.second.width } + 2f
			val top = rects.first().second.y - 2f
			graphics.color = Color(24, 26, 30, 205)
			graphics.fill(RoundRectangle2D.Float(left, top, right - left, 28f, 14f, 14f))
			for ((part, rect) in rects) {
				if (hover.part == part) {
					graphics.color = if (part == StripPart.DELETE) OrganizerColors.danger else Color(255, 255, 255, 60)
					graphics.fill(RoundRectangle2D.Float(rect.x, rect.y, rect.width, rect.height, 12f, 12f))
				}
				val icon = when (part) {
					StripPart.DELETE -> "svg/trash.svg"
					StripPart.ROTATE_RIGHT -> "svg/rotateRight.svg"
					StripPart.ROTATE_LEFT -> "svg/rotateLeft.svg"
					else -> "svg/preview.svg"
				}
				svgIcon(icon, 14, Color.WHITE).paintIcon(this, graphics, (rect.x + 5f).roundToInt(), (rect.y + 5f).roundToInt())
			}
			graphics.composite = composite
		}

		private fun paintAddSlot(graphics: Graphics2D, columns: Int) {
			val origin = slotOrigin(pages.size, columns)
			val box = RoundRectangle2D.Float(origin.x + 8f, origin.y + 8f, thumbWidth - 16f, thumbHeight - 16f, 14f, 14f)
			val hovered = hover.part == StripPart.ADD
			val accent = OrganizerColors.accent
			if (hovered) {
				graphics.color = accent.withAlpha(0.08f)
				graphics.fill(box)
			}
			graphics.color = if (hovered) accent else OrganizerColors.cardBorder
			graphics.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(6f, 5f), 0f)
			graphics.draw(box)
			val centerX = box.centerX.toFloat()
			val centerY = box.centerY.toFloat()
			graphics.stroke = BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
			graphics.color = if (hovered) accent else OrganizerColors.secondaryText
			graphics.draw(java.awt.geom.Line2D.Float(centerX - 9f, centerY, centerX + 9f, centerY))
			graphics.draw(java.awt.geom.Line2D.Float(centerX, centerY - 9f, centerX, centerY + 9f))
		}

		private fun paintSplitAffordance(graphics: Graphics2D, columns: Int) {
			if (hoverGap <= 0 || drag != null || hoverGap >= pages.size) return
			val rect = splitButtonRect(hoverGap, columns)
			val origin = slotOrigin(hoverGap, columns)
			val accent = OrganizerColors.accent
			val hovered = hover.part == StripPart.SPLIT
			graphics.color = accent.withAlpha(0.55f)
			graphics.stroke = BasicStroke(1.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 1f, floatArrayOf(4f, 4f), 0f)
			graphics.draw(java.awt.geom.Line2D.Float(rect.centerX.toFloat(), origin.y + 4f, rect.centerX.toFloat(), origin.y + thumbHeight - 4f))
			graphics.color = if (hovered) accent else OrganizerColors.card
			graphics.fill(Ellipse2D.Float(rect.x, rect.y, rect.width, rect.height))
			graphics.color = accent
			graphics.stroke = BasicStroke(1.5f)
			graphics.draw(Ellipse2D.Float(rect.x, rect.y, rect.width, rect.height))
			svgIcon("svg/menu-cut.svg", 14, if (hovered) Color.WHITE else accent)
				.paintIcon(this, graphics, (rect.x + 6f).roundToInt(), (rect.y + 6f).roundToInt())
		}

		private fun paintCaret(graphics: Graphics2D, columns: Int) {
			if (caretAlpha <= 0f || caretIndex < 0) return
			val index = caretIndex.coerceIn(0, pages.size)
			val (x, top) = if (index < pages.size || pages.isEmpty()) {
				val origin = slotOrigin(index, columns)
				origin.x - CELL_GAP / 2f to origin.y.toFloat()
			} else {
				val origin = slotOrigin(pages.size - 1, columns)
				origin.x + thumbWidth + CELL_GAP / 2f to origin.y.toFloat()
			}
			val accent = OrganizerColors.accent.withAlpha(caretAlpha)
			graphics.color = accent
			graphics.fill(RoundRectangle2D.Float(x - 1.5f, top + 2f, 3f, thumbHeight - 4f, 3f, 3f))
			graphics.fill(Ellipse2D.Float(x - 4.5f, top - 3f, 9f, 9f))
			graphics.fill(Ellipse2D.Float(x - 4.5f, top + thumbHeight - 6f, 9f, 9f))
		}

		// -------------------------------------------------------- Scrollable

		override fun getPreferredSize(): Dimension = Dimension(
			if (expanded) 100 else contentWidth(),
			(if (displayHeight < 0) contentHeight().toFloat() else displayHeight).roundToInt(),
		)

		override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

		override fun getScrollableUnitIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) =
			if (orientation == SwingConstants.HORIZONTAL) stepX / 2 else 24

		override fun getScrollableBlockIncrement(visibleRect: Rectangle, orientation: Int, direction: Int) =
			if (orientation == SwingConstants.HORIZONTAL) max(stepX, visibleRect.width - stepX) else visibleRect.height

		override fun getScrollableTracksViewportWidth() = expanded

		override fun getScrollableTracksViewportHeight() = true
	}

	/** Full-size page viewer over the whole window. */
	private inner class PageLightbox(private var pageId: Long) : JComponent() {
		private var openness = 0f
		private var closing = false
		private var slide = 1f
		private var slideDirection = 0
		private var angle = Float.NaN
		private var targetAngle = 0f
		private var hovered: LightboxButton? = null
		private val resizeListener = object : ComponentAdapter() {
			override fun componentResized(e: ComponentEvent) {
				bounds = overlayBounds()
				scheduleThumbnailRequests()
			}
		}
		var pageBoxWidth = 800f
			private set
		var pageBoxHeight = 1000f
			private set

		init {
			isOpaque = false
			isFocusable = true
			val mouse = object : MouseAdapter() {
				override fun mouseMoved(e: MouseEvent) {
					val button = buttonAt(e.point)
					if (button != hovered) {
						hovered = button
						cursor = if (button != null) Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) else Cursor.getDefaultCursor()
						repaint()
					}
				}

				override fun mouseClicked(e: MouseEvent) {
					if (!SwingUtilities.isLeftMouseButton(e) || closing) return
					when (buttonAt(e.point)) {
						LightboxButton.PREVIOUS -> navigate(-1)
						LightboxButton.NEXT -> navigate(1)
						LightboxButton.ROTATE_LEFT -> rotatePages(setOf(pageId), -90)
						LightboxButton.ROTATE_RIGHT -> rotatePages(setOf(pageId), 90)
						LightboxButton.DELETE -> deleteCurrentPage()
						LightboxButton.CLOSE -> close()
						null -> if (!pageBounds().contains(e.point)) close()
					}
				}

				override fun mouseWheelMoved(e: MouseWheelEvent) {
					if (e.wheelRotation != 0) navigate(e.wheelRotation.sign)
				}
			}
			addMouseListener(mouse)
			addMouseMotionListener(mouse)
			addMouseWheelListener(mouse)

			fun bind(keyStroke: String, action: () -> Unit) {
				getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(keyStroke), keyStroke)
				actionMap.put(keyStroke, object : AbstractAction() {
					override fun actionPerformed(e: ActionEvent?) = action()
				})
			}
			bind("ESCAPE") { close() }
			bind("SPACE") { close() }
			bind("LEFT") { navigate(-1) }
			bind("RIGHT") { navigate(1) }
			bind("UP") { navigate(-1) }
			bind("DOWN") { navigate(1) }
			bind("HOME") { navigate(Int.MIN_VALUE / 2) }
			bind("END") { navigate(Int.MAX_VALUE / 2) }
			bind("DELETE") { deleteCurrentPage() }
			bind("ctrl R") { rotatePages(setOf(pageId), 90) }
			bind("ctrl shift R") { rotatePages(setOf(pageId), -90) }
			bind("ctrl Z") { undo() }
			bind("ctrl Y") { redo() }
		}

		override fun addNotify() {
			super.addNotify()
			rootPane?.contentPane?.addComponentListener(resizeListener)
		}

		override fun removeNotify() {
			rootPane?.contentPane?.removeComponentListener(resizeListener)
			super.removeNotify()
		}

		private fun currentDocument() = documentOf(pageId)

		private fun currentPage() = currentDocument()?.pages?.firstOrNull { it.id == pageId }

		fun wantedPages(): List<OrganizerPage> {
			val document = currentDocument() ?: return emptyList()
			val index = document.pages.indexOfFirst { it.id == pageId }
			return listOfNotNull(document.pages.getOrNull(index), document.pages.getOrNull(index + 1), document.pages.getOrNull(index - 1))
		}

		private fun navigate(delta: Int) {
			val document = currentDocument() ?: return
			val index = document.pages.indexOfFirst { it.id == pageId }
			val next = (index.toLong() + delta).coerceIn(0, document.pages.lastIndex.toLong()).toInt()
			if (next == index) return
			pageId = document.pages[next].id
			slide = 0f
			slideDirection = (next - index).sign
			angle = Float.NaN
			selectOnly(pageId)
			rowViews[document.id]?.strip?.scrollToPage(next)
			scheduleThumbnailRequests()
			requestFrames()
			repaint()
		}

		private fun deleteCurrentPage() {
			val document = currentDocument() ?: return
			val index = document.pages.indexOfFirst { it.id == pageId }
			val deleted = pageId
			val neighbour = document.pages.getOrNull(index + 1) ?: document.pages.getOrNull(index - 1)
			if (neighbour != null) {
				pageId = neighbour.id
				slide = 0f
				slideDirection = if (neighbour == document.pages.getOrNull(index + 1)) 1 else -1
				angle = Float.NaN
			}
			deletePages(setOf(deleted))
		}

		fun onDocumentsChanged() {
			val page = currentPage()
			if (page == null) {
				close()
				return
			}
			val shownRotation = Math.floorMod(targetAngle.roundToInt(), 360)
			if (!angle.isNaN() && shownRotation != page.rotation)
				targetAngle += Math.floorMod(page.rotation - shownRotation + 180, 360) - 180
			requestFrames()
			repaint()
		}

		fun close() {
			if (closing) return
			closing = true
			requestFrames()
		}

		fun advance(deltaMs: Float): Boolean {
			var active = false
			val openTarget = if (closing) 0f else 1f
			if (openness != openTarget) {
				openness = if (closing) max(0f, openness - deltaMs / 140f) else min(1f, openness + deltaMs / 170f)
				active = true
			}
			if (slide < 1f) {
				slide = min(1f, slide + deltaMs / 190f)
				active = true
			}
			if (!angle.isNaN() && angle != targetAngle) {
				angle = approach(angle, targetAngle, 1f - exp(-deltaMs / 45f), 0.25f)
				active = true
			}
			if (closing && openness <= 0f) {
				parent?.let { parent ->
					parent.remove(this)
					parent.repaint()
				}
				lightbox = null
				currentDocument()?.let { rowViews[it.id]?.strip?.requestFocusInWindow() }
				scheduleThumbnailRequests()
				return false
			}
			if (active) repaint()
			return active
		}

		private fun pageArea(): Rectangle2D.Float {
			val box = Rectangle2D.Float(96f, 64f, width - 192f, height - 150f)
			pageBoxWidth = max(100f, box.width)
			pageBoxHeight = max(100f, box.height)
			return box
		}

		private fun pageBounds(): Rectangle2D.Float {
			val page = currentPage() ?: return Rectangle2D.Float()
			val box = pageArea()
			return fittedPaperBounds(page.size, targetAngle, box.centerX.toFloat(), box.centerY.toFloat(), box.width, box.height)
		}

		private fun buttonRects(): Map<LightboxButton, Rectangle2D.Float> {
			val document = currentDocument() ?: return emptyMap()
			val index = document.pages.indexOfFirst { it.id == pageId }
			return buildMap {
				if (index > 0) put(LightboxButton.PREVIOUS, Rectangle2D.Float(24f, height / 2f - 24f, 48f, 48f))
				if (index < document.pages.lastIndex) put(LightboxButton.NEXT, Rectangle2D.Float(width - 72f, height / 2f - 24f, 48f, 48f))
				val top = 16f
				listOf(LightboxButton.CLOSE, LightboxButton.DELETE, LightboxButton.ROTATE_RIGHT, LightboxButton.ROTATE_LEFT).forEachIndexed { position, button ->
					put(button, Rectangle2D.Float(width - 56f - position * 44f, top, 40f, 40f))
				}
			}
		}

		private fun buttonAt(point: Point) = buttonRects().entries.firstOrNull { it.value.contains(point) }?.key

		override fun paintComponent(graphics: Graphics) {
			val page = currentPage() ?: return
			val document = currentDocument() ?: return
			if (angle.isNaN()) {
				angle = page.rotation.toFloat()
				targetAngle = angle
			}
			val graphics2D = graphics.create() as Graphics2D
			try {
				graphics2D.enableQualityRendering()
				val eased = 1f - (1f - openness).pow(3)
				graphics2D.color = Color(12, 14, 18, (215 * eased).roundToInt())
				graphics2D.fillRect(0, 0, width, height)
				graphics2D.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, eased)

				val box = pageArea()
				val slideEased = 1f - (1f - slide).pow(3)
				val scale = 0.94f + 0.06f * eased
				val largeKey = PageImageKey(page.source, page.pageIndex, true)
				val image = imageCache[largeKey]?.image ?: thumbnailFor(page)?.first
				val pageComposite = graphics2D.composite
				graphics2D.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, eased * (0.35f + 0.65f * slideEased))
				paintPaper(
					graphics2D,
					page,
					box.centerX.toFloat() + (1f - slideEased) * 46f * slideDirection,
					box.centerY.toFloat(),
					box.width * scale,
					box.height * scale,
					angle,
					image,
					1f,
					largeKey in imageCache.failed,
					elevation = 1f,
					selected = false,
				)
				graphics2D.composite = pageComposite
				if (imageCache[largeKey] == null && largeKey !in imageCache.failed && page.source.kind != OrganizerSourceKind.BLANK) {
					paintSpinner(graphics2D, width - 40f, height - 40f, 9f, (System.nanoTime() / 2_500_000L % 360).toFloat(), Color.WHITE)
					requestFrames(100)
				}

				val index = document.pages.indexOfFirst { it.id == pageId }
				val baseFont = UIManager.getFont("semibold.font") ?: font
				graphics2D.font = baseFont.deriveFont(16f)
				graphics2D.color = Color.WHITE
				val counter = "${index + 1} / ${document.pages.size}"
				val counterWidth = graphics2D.fontMetrics.stringWidth(counter)
				FlatUIUtils.drawString(this, graphics2D, counter, (width - counterWidth) / 2, height - 52)
				graphics2D.font = font.deriveFont(12.5f)
				graphics2D.color = Color(255, 255, 255, 170)
				val details = buildString {
					append(documentName(document.id))
					append("  ·  ")
					when (page.source.kind) {
						OrganizerSourceKind.PDF -> append("${page.source.displayName}, página ${page.pageIndex + 1}")
						OrganizerSourceKind.IMAGE -> append(page.source.displayName)
						OrganizerSourceKind.BLANK -> append("Página en blanco")
					}
					append("  ·  ")
					append(page.size.rotated(page.rotation).description)
				}
				val detailsWidth = graphics2D.fontMetrics.stringWidth(details)
				FlatUIUtils.drawString(this, graphics2D, details, (width - detailsWidth) / 2, height - 30)

				for ((button, rect) in buttonRects()) {
					val isHovered = hovered == button
					graphics2D.color = when {
						isHovered && button == LightboxButton.DELETE -> OrganizerColors.danger
						isHovered -> Color(255, 255, 255, 70)
						else -> Color(255, 255, 255, 26)
					}
					graphics2D.fill(Ellipse2D.Float(rect.x, rect.y, rect.width, rect.height))
					val icon = when (button) {
						LightboxButton.PREVIOUS -> "svg/left.svg"
						LightboxButton.NEXT -> "svg/right.svg"
						LightboxButton.ROTATE_LEFT -> "svg/rotateLeft.svg"
						LightboxButton.ROTATE_RIGHT -> "svg/rotateRight.svg"
						LightboxButton.DELETE -> "svg/trash.svg"
						LightboxButton.CLOSE -> "svg/remove.svg"
					}
					val iconSize = if (button == LightboxButton.PREVIOUS || button == LightboxButton.NEXT) 22 else 18
					svgIcon(icon, iconSize, Color.WHITE).paintIcon(
						this,
						graphics2D,
						(rect.centerX - iconSize / 2.0).roundToInt(),
						(rect.centerY - iconSize / 2.0).roundToInt(),
					)
				}
			} finally {
				graphics2D.dispose()
			}
		}
	}
}

// ---------------------------------------------------------------- Support

internal inline fun Container.add(constraints: Any? = null, component: () -> Component) {
	add(component(), constraints)
}

private class JButtonBlue(text: String? = null, icon: Icon? = null) : JButton(text, icon) {
	override fun isDefaultButton(): Boolean = true
}

/** Paints the SVG icon white while the item is highlighted, and runs on left click instead of on mouse release. */
private class CustomMenuItem(text: String, icon: Icon? = null, onLeftClick: (() -> Unit)? = null) : JMenuItem(text, icon) {
	init {
		addChangeListener {
			(icon as? FlatSVGIcon)?.colorFilter = if (isSelected || isArmed) FlatSVGIcon.ColorFilter { Color.WHITE } else null
		}
		if (onLeftClick != null)
			addActionListener { onLeftClick() }
		addMouseListener(object : MouseAdapter() {
			override fun mouseClicked(e: MouseEvent) {
				if (SwingUtilities.isLeftMouseButton(e)) doClick()
			}
		})
	}

	override fun fireMenuDragMouseReleased(event: MenuDragMouseEvent?) {}
}

private object FileDropSupport {
	fun canContainDroppedFiles(transferable: Transferable): Boolean = transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)

	fun extractDroppedFiles(transferable: Transferable): List<File> = runCatching {
		(transferable.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>).orEmpty().filterIsInstance<File>()
	}.getOrDefault(emptyList())
}

private fun JTextComponent.addTextChangeListener(onChange: () -> Unit) {
	document.addDocumentListener(object : DocumentListener {
		override fun insertUpdate(e: DocumentEvent?) = onChange()
		override fun removeUpdate(e: DocumentEvent?) = onChange()
		override fun changedUpdate(e: DocumentEvent?) = onChange()
	})
}

private fun openFileForUser(file: File) = Desktop.getDesktop().open(file)

private fun openFileInOSExplorer(path: Path) {
	ProcessBuilder(if (Files.isDirectory(path)) listOf("explorer.exe", path.toString()) else listOf("explorer.exe", "/select,", path.toString())).start()
}

private fun blendColors(background: Color, foreground: Color, foregroundWeight: Float): Color {
	val weight = foregroundWeight.coerceIn(0f, 1f)
	return Color(
		(background.red * (1f - weight) + foreground.red * weight).roundToInt(),
		(background.green * (1f - weight) + foreground.green * weight).roundToInt(),
		(background.blue * (1f - weight) + foreground.blue * weight).roundToInt(),
	)
}

private fun String.escapeHtml(): String = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun Throwable.pdfUtilityReadableMessage(): String =
	generateSequence(this) { it.cause }
		.mapNotNull { it.message?.trim()?.takeIf(String::isNotBlank) }
		.firstOrNull()
		?: "Se produjo un error inesperado al procesar este PDF."
