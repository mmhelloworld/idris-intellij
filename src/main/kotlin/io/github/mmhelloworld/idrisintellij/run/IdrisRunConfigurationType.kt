package io.github.mmhelloworld.idrisintellij.run

import com.intellij.execution.configurations.ConfigurationFactory
import com.intellij.execution.configurations.ConfigurationTypeBase
import com.intellij.execution.configurations.RunConfiguration
import com.intellij.openapi.project.Project
import io.github.mmhelloworld.idrisintellij.lang.IdrisIcons

/** Run/debug an Idris program compiled by the JVM backend. */
class IdrisRunConfigurationType : ConfigurationTypeBase(
    ID,
    "Idris",
    "Build an Idris package and run its executable on the JVM",
    IdrisIcons.FILE,
) {
    init {
        addFactory(object : ConfigurationFactory(this) {
            override fun getId(): String = ID
            override fun createTemplateConfiguration(project: Project): RunConfiguration =
                IdrisRunConfiguration(project, this, "Idris")
        })
    }

    companion object {
        const val ID = "IdrisRunConfiguration"
    }
}
