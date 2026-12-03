# Module packages

## DarwinPlayground.mpk

Darwin (OpenText Content Server) request console. Built with Mendix 10.24.23. Needs `Atlas_Core` and `DataWidgets`,
which a standard app already has. The package brings its Java, the bundled API spec and `userlib/snakeyaml-2.2.jar`.

After importing:

1. Call `DarwinPlayground.ASU_DarwinPlayground` from the app's after-startup microflow (creates the settings and imports the spec).
2. Give the module role `DarwinPlayground.Admin` to the user role that may use it.
3. Add a menu item for the page `DarwinPlayground.Console` (URL `/p/darwin-console`).
4. Open the page and press **Settings**: the defaults point to a local mock on port 9191. Enter your own addresses and credentials.

Notes:

- Developer tool: it sends any request with the configured credentials, and stores them as plain text in the database.
- Import tested on 10.24.23 (0 errors) and on a blank 11.12.5 app (2 CE0463 errors: run **Update all widgets**).
- Importing into 11.12.5 with `mx module-import` on the command line turns a multi-file (MPR v2) project into a single
  file. Import through Studio Pro instead, and check your Git changes before committing.

Export again (from the project folder):

```powershell
& "C:\Program Files\Mendix\10.24.23.117076\modeler\mx.exe" create-module-package -m -l -e '^(widgets|vendorlib)' -d mpks MendixUtilityStudioPro10.mpr DarwinPlayground
```
