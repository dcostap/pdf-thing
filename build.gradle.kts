import java.security.MessageDigest

plugins {
	kotlin("jvm") version "2.4.10"
	application
}

// A tag like "v1.2.0" sets the version. Other builds use the default.
version = providers.environmentVariable("GITHUB_REF_NAME").orNull
	?.takeIf { it.matches(Regex("""v\d+(\.\d+){0,2}""")) }
	?.drop(1)
	?: "1.0.0"

repositories {
	mavenCentral()
}

dependencies {
	implementation("com.formdev:flatlaf:3.7.2")
	implementation("com.formdev:flatlaf-extras:3.7.2")
	implementation("com.miglayout:miglayout-swing:11.4.2")
	implementation("org.apache.pdfbox:pdfbox:3.0.3")
}

kotlin {
	jvmToolchain(21)
}

application {
	mainClass = "pdforganizer.MainKt"
}

// ---------------------------------------------------------------- Windows .exe
//
// 1. jpackage makes an app folder: a native launcher, the jars and a trimmed Java runtime.
// 2. The folder goes into a zip.
// 3. A small C# launcher embeds the zip. On the first run, it extracts the zip to %LOCALAPPDATA% and starts the app.
//    Later runs start the app at once. csc.exe comes with the .NET Framework in every Windows 10 and 11.

val appName = "Organizar PDFs"
val jdkHome = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(21) }.map { it.metadata.installationPath }
val appImageDir = layout.buildDirectory.dir("app-image")

val appImage by tasks.registering(Exec::class) {
	dependsOn(tasks.installDist)
	val libDir = layout.buildDirectory.dir("install/${project.name}/lib")
	val mainJar = tasks.jar.flatMap { it.archiveFileName }
	inputs.dir(libDir)
	inputs.file("packaging/app.ico")
	outputs.dir(appImageDir)
	doFirst {
		delete(appImageDir)
		executable = jdkHome.get().file("bin/jpackage.exe").asFile.path
	}
	args(
		"--type", "app-image",
		"--name", appName,
		"--app-version", version,
		"--icon", file("packaging/app.ico").path,
		"--input", libDir.get().asFile.path,
		"--main-jar", mainJar.get(),
		"--main-class", application.mainClass.get(),
		"--dest", appImageDir.get().asFile.path,
		"--add-modules", "java.desktop,java.logging,java.prefs,jdk.localedata,jdk.unsupported",
		"--jlink-options", "--strip-debug --strip-native-commands --no-man-pages --no-header-files --include-locales=en,es",
	)
}

val appZip by tasks.registering(Zip::class) {
	dependsOn(appImage)
	from(appImageDir.map { it.dir(appName) })
	archiveFileName = "app.zip"
	destinationDirectory = layout.buildDirectory.dir("launcher")
	isPreserveFileTimestamps = false
	isReproducibleFileOrder = true
}

tasks.register<Exec>("windowsExe") {
	group = "distribution"
	description = "Builds build/dist/OrganizarPDFs.exe, one file with the app and its Java runtime."
	dependsOn(appZip)
	val zip = appZip.flatMap { it.archiveFile }
	val buildIdFile = layout.buildDirectory.file("launcher/build-id")
	val exe = layout.buildDirectory.file("dist/OrganizarPDFs.exe")
	inputs.file(zip)
	inputs.files("packaging/Launcher.cs", "packaging/app.ico")
	outputs.file(exe)
	doFirst {
		// Each different app gets its own folder in %LOCALAPPDATA%, so a new .exe never runs old files.
		val digest = MessageDigest.getInstance("SHA-256").digest(zip.get().asFile.readBytes())
		buildIdFile.get().asFile.writeText("$version-" + digest.take(6).joinToString("") { "%02x".format(it) })
		exe.get().asFile.parentFile.mkdirs()
	}
	executable = "${System.getenv("WINDIR")}\\Microsoft.NET\\Framework64\\v4.0.30319\\csc.exe"
	args(
		"/nologo",
		"/target:winexe",
		"/optimize+",
		"/out:${exe.get().asFile.path}",
		"/win32icon:${file("packaging/app.ico").path}",
		"/resource:${zip.get().asFile.path},app.zip",
		"/resource:${buildIdFile.get().asFile.path},build-id",
		"/reference:System.IO.Compression.dll",
		"/reference:System.IO.Compression.FileSystem.dll",
		file("packaging/Launcher.cs").path,
	)
}
