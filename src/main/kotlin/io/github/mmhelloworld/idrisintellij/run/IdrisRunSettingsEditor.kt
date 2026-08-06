package io.github.mmhelloworld.idrisintellij.run

import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.options.SettingsEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.TextFieldWithBrowseButton
import com.intellij.ui.RawCommandLineEditor
import com.intellij.util.ui.FormBuilder
import javax.swing.JComponent

class IdrisRunSettingsEditor(project: Project) : SettingsEditor<IdrisRunConfiguration>() {

    private val ipkgField = TextFieldWithBrowseButton().apply {
        addBrowseFolderListener(
            "Select Idris Package File",
            "The .ipkg whose executable should run (leave empty to use the project root's only .ipkg)",
            project,
            FileChooserDescriptorFactory.createSingleFileDescriptor("ipkg"),
        )
    }
    private val programArgumentsField = RawCommandLineEditor()
    private val vmOptionsField = RawCommandLineEditor()

    override fun resetEditorFrom(configuration: IdrisRunConfiguration) {
        ipkgField.text = configuration.ipkgPath
        programArgumentsField.text = configuration.programArguments
        vmOptionsField.text = configuration.vmOptions
    }

    override fun applyEditorTo(configuration: IdrisRunConfiguration) {
        configuration.ipkgPath = ipkgField.text.trim()
        configuration.programArguments = programArgumentsField.text.trim()
        configuration.vmOptions = vmOptionsField.text.trim()
    }

    override fun createEditor(): JComponent = FormBuilder.createFormBuilder()
        .addLabeledComponent("Package file (.ipkg):", ipkgField)
        .addLabeledComponent("Program arguments:", programArgumentsField)
        .addLabeledComponent("JVM options:", vmOptionsField)
        .panel
}
