# ATAN OS

ATAN OS is an ongoing ARM64 system and Android-hosted guest environment project.

## Current architecture
- **ATAN OS Kernel** is the system kernel under development.
- **ATAN SO** is the Android host application and runtime entry point; it does not replace Android.
- **ATAN Service** provides local integration and request validation.
- **ATAN Server** handles identity, policy, permissions, and management coordination.
- **ATAN King Control** is the owner management interface.

## Development status
The current application uses Android as its host and QEMU as the transitional guest engine. QEMU/CI success does not prove booting on a physical phone. The native aNS runtime is under development and must pass its own tests before replacing QEMU. Features and device compatibility are not considered complete without documented implementation and tests.

## Repository layout
- `ATAN-OS/` — kernel, runtime, system services, and documentation.
- `ATAN-OS-APP/` — Android host application and related modules.
- `docs/` — project documentation and archived workflow definitions.

## Public CI
Public workflows are intended to run tests, lint, and debug builds only. Release signing and publishing require separate protected configuration and are not part of the initial public-source workflow.

## Licensing
No open-source license is granted by this README. All rights remain with their respective rights holders unless a separate license is added.