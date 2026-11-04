package pdforganizer

import com.formdev.flatlaf.FlatIntelliJLaf
import com.formdev.flatlaf.FlatLaf
import com.formdev.flatlaf.extras.FlatSVGUtils
import net.miginfocom.swing.MigLayout
import java.awt.event.KeyEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.io.File
import javax.swing.*
import javax.swing.border.EmptyBorder

/** Arguments are files to open, for example the files dropped on the .exe. */
fun main(args: Array<String>) {
	UIManager.put("ScrollBar.width", 13)
	UIManager.put("Component.focusWidth", 1)
	ToolTipManager.sharedInstance().initialDelay = 350
	FlatLaf.setUseNativeWindowDecorations(true)
	FlatIntelliJLaf.setup()

	SwingUtilities.invokeLater {
		val workspace = PdfOrganizerWorkspace()
		JFrame("Organizar PDFs").apply {
			iconImages = FlatSVGUtils.createWindowIconImages("/app.svg")
			defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
			setSize(1400, 900)
			setLocationRelativeTo(null)
			add {
				JPanel(MigLayout("fill, insets 0, gap 0, wrap 1", "[grow, fill]", "[grow, fill][]")).apply {
					add(workspace, "grow")
					add {
						JPanel(MigLayout("insets 0", "[grow, fill]", "[]")).apply {
							border = EmptyBorder(5, 4, 8, 10)
							add(workspace.statusBar)
						}
					}
					registerKeyboardAction(
						{ workspace.handleEscape() },
						KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
						JComponent.WHEN_IN_FOCUSED_WINDOW,
					)
				}
			}
			addWindowListener(object : WindowAdapter() {
				override fun windowClosing(e: WindowEvent) {
					if (!workspace.confirmClose()) return
					workspace.release()
					dispose()
				}
			})
			extendedState = JFrame.MAXIMIZED_BOTH
			isVisible = true
		}
		if (args.isNotEmpty())
			workspace.importFiles(args.map(::File))
	}
}
