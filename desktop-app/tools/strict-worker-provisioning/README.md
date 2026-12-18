# Strict worker offline provisioning

This utility creates a fresh administrator-owned installation for one archive and one profile. It never launches the application. Installation is an explicit elevated operation. Validation performs no installation or AppContainer profile creation.

## Trust requirements

Use a reviewed, signed or independently hash-verified provisioner from an administrator-controlled location. The .NET SDK and runtime used to build or execute it must also be trusted. Obtain the manifest SHA-256 through an authenticated independent channel. The manifest author must independently verify the complete packaged application, JRE, native libraries, launcher inventory and approved origins. Hashing untrusted input yourself does not establish trust.

Choose a fresh lowercase 32-digit GUID as InstallId. Before inventory signing, prepare the packaged application configuration to use the intended absolute provision path under Program Files\OrbitStrict-<InstallId>\provision. Configure the strict policy and verify the resulting JVM options in app/Auras-Orbit.cfg. The packaged Compose configuration normally points compose.application.resources.dir to $APPDIR\resources. If overriding browser discovery, set a trusted absolute auras.plugin.browser.dir to the installed application\app\resources\plugin-browser directory. Never modify installed configuration after inventory approval.

The installer creates the selected directory directly under Program Files and refuses an existing directory, redirected ancestors and writable installation parents. It pins ancestor directory handles without delete sharing while installing. The application and provision directories are siblings. The native launcher can therefore verify the immutable application tree without traversing writable data. The root and its children have protected administrator/system ACLs and read/execute access for the specified host user and dedicated package SID. Only the scoped data directory grants the package write access. New files are checked against the inventory while copying.

A failed installation can leave an incomplete protected directory or AppContainer profile. Do not use it. Have an administrator inspect and remove it through the organization's trusted maintenance process. The AppContainer profile is created in the installing account's context. Use the intended interactive account's elevated token. Cross-account provisioning needs separate qualification.

## Inputs

The runtime source directory is the packaged Auras-Orbit directory containing Auras-Orbit.exe, app and runtime. Provide a UTF-8 JSON manifest. Hash values below are placeholders.

```json
{
  "InstallId": "0123456789abcdef0123456789abcdef",
  "Files": [
    { "Path": "Auras-Orbit.exe", "Sha256": "<sha256>" },
    { "Path": "app/Auras-Orbit.cfg", "Sha256": "<sha256>" }
  ],
  "PluginSha256": "<sha256>",
  "ProfileCanonicalPath": "C:\\Users\\Example\\AppData\\Local\\Orbit\\profile",
  "Origins": ["https://provider.example", "https://cdn.example:8443"]
}
```

The Files example is incomplete. Include every packaged file, including runtime/bin/server/jvm.dll, runtime/lib/jvm.cfg, all classpath JARs and the native hosts and loader under app/resources/plugin-browser. The tool checks required paths and every app.classpath entry in the packaged configuration. The complete inventory and other JVM options still require independent approval. Origins must be exact canonical HTTPS origins without a trailing slash or credentials.

The profile path must match the desktop JVM's File.getCanonicalPath() result exactly, including case. The application hashes its UTF-8 bytes with SHA-256 to locate the profile directory. Obtain the value from the trusted host for the intended profile before approving the manifest. The host user SID must identify the intended desktop account.

## Commands

Build in a trusted environment with the .NET 10 SDK.

```powershell
dotnet build -c Release
```

From a trusted location, validate the inputs with the independently obtained manifest hash.

```powershell
dotnet StrictWorkerProvisioner.dll validate manifest.json <manifest-sha256> <packaged-app-directory> <plugin.cs3> <host-user-sid>
```

An administrator may explicitly use `install` in place of `validate` after reviewing the manifest and environment. The command prints the application root and provision directory on success. It does not change machine policy, modify existing installations or run the staged program. Launch only the installed application\Auras-Orbit.exe after verifying the configured strict policy, provision path and profile identity. Application configuration must be approved before installation.

## Validation and limitations

`Test-Validation.ps1 -ProvisionerDll <absolute-dll-path>` creates temporary synthetic files and exercises valid input, wrong manifest hash, missing executable and tampered JAR. It does not invoke installation.

Privileged installation, AppContainer creation, effective ACLs under the target Windows account, native process launch, runtime dependency completeness and actual network requests require independent qualification on a disposable Windows system. No automatic updates or uninstall are provided. The utility cannot establish the authenticity of its executable or an operator-supplied digest. Source checks reject reparse points and recheck copied bytes, but source paths are not pinned throughout validation. The authenticated hash is the authority for copied content.

## Recovery after forced termination

A forcibly terminated worker may leave `plugin-*` staging directories in its scoped data directory. The worker fails closed when the retained stage limit is reached.

Stop the application and all associated worker processes. Verify the installer-owned scope and its exact data path against the approved installation record. An administrator should inspect stale stages with trusted tooling and remove only confirmed stale entries without following reparse points. Treat worker-writable contents as untrusted. If identity or safe removal cannot be established, provision a fresh scope. Never recursively delete worker-controlled trees from the host application.
