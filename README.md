# PDF thing

Just a PDF common editing utility app.

Split, merge and reorder PDF pages.

- Drop PDFs or images in the window. Each file becomes a row of pages.
- Drag pages between rows. Rotate, delete, duplicate and select many pages at once.
- Split a row with the scissors between two pages. Merge all rows into one.
- Save each row as a new PDF.

## Download

Get `OrganizarPDFs.exe` from the [latest release](../../releases/latest). It is one file, with Java included. You do not install it.

The first start extracts the app to `%LOCALAPPDATA%\Organizar PDFs` and takes a few seconds. Later starts take less than a second. You can also drop PDF files on the .exe to open them.

Windows SmartScreen can show a warning, because the .exe has no signature. Click "Más información", then "Ejecutar de todas formas".

## Build

You need JDK 21 and Windows.

```
./gradlew run --args="a.pdf b.pdf"   # run from the sources
./gradlew windowsExe                 # make build/dist/OrganizarPDFs.exe
```

Each push to `main` builds the .exe on GitHub Actions. A tag like `v1.2.0` also publishes it as a release.
