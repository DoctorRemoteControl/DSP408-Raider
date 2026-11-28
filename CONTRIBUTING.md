# Contributing

Use **English** for maintained documentation, new comments, diagnostics, commit
messages and pull requests. Preserve original captures, protocol evidence and
historical script text in their original form.

## Build and review

Use JDK 21 and Maven. In the common DSP408 workspace run `mvn -B -ntp verify`.
For a standalone checkout, provide the independent `dsp408-protocol` source
checkout alongside Raider, then run:

```bash
bash ci/verify.sh
```

An alternative location is accepted through `DSP408_PROTOCOL_DIR`. The script
installs that shared library locally before verifying Raider. The library is
not currently published by this repository, so cloning Raider alone does not
provide its source or Maven artifact. The workspace lock records committed
component revisions; see [Development](docs/DEVELOPMENT.md).

## Automated verification

The [GitHub Actions workflow](.github/workflows/verify.yml) prepares
verification on pushes, pull requests and manual runs. It checks out
`DoctorRemoteControl/dsp408-protocol` at the full commit SHA recorded in
[`ci/protocol-revision`](ci/protocol-revision), validates the SHA format and
runs `ci/verify.sh` with Java 21 and a fresh temporary Maven repository. The
actions themselves are pinned to full commits and no dependency cache is
used. Automated verification must not contact a physical DSP.

The Linux job also runs the optional USB capture helper's Python3 pipe tests:
`python3 -m unittest discover -s tools -p 'test_capture_usbmon.py'` from Raider.
These tests require no root access, USB device or third-party Python packages.

The protocol source repository and locked commit must be available before
this workflow can verify Raider on GitHub. Published build results are listed
in [GitHub Actions](https://github.com/DoctorRemoteControl/DSP408-Raider/actions/workflows/verify.yml).
The workflow assumes readable protocol source without an additional secret;
private cross-repository access needs separate authentication configuration.

After a reviewed protocol update, publish its source commit and update
`ci/protocol-revision` to that exact full SHA before verifying Raider.
Local `ci/verify.sh` builds the supplied source checkout, including local
changes; it does not automatically fetch or enforce the hosted revision.

Keep commits focused: compiler/executor, parameter application, and documentation
can be reviewed separately. Stage explicit paths, review `git diff --cached`,
and run the relevant tests before committing. Finish code changes with the
complete Maven verification. Existing Controller changes are a separate review.

## Source and evidence

- Keep pure planning separate from active application and transport.
- Test hardware-dependent behavior with saved wire fixtures and injected
  sessions. Automated verification must not contact a physical DSP.
- Document firmware, units, raw encoding and separate read/write evidence.
  Check the source fixture when promoting an inferred mapping.
- A check never executes a script. `run`, `apply`, existing writers and raw
  scripts can perform real operations and must be described accordingly.
- Use synthetic data or reviewed excerpts for test fixtures. Preserve the
  provenance of observations when updating the firmware catalogs.

## Git hygiene

Text is normalized to LF in Git; Windows command scripts may use CRLF on
checkout. Existing working files do not need a mass newline rewrite. The local
`core.autocrlf=input` setting can remove CRLF-only status noise without modifying
working bytes. Avoid bulk `git add --renormalize` over evidence.

Build output belongs in `target/`. Use the current
`target/dsp-raider.jar` for verification.

Do not commit credentials or runtime state. Preserve the [project license](LICENSE)
and bundled dependency notices. `ci/verify.sh` provides the local verification
command for a correctly assembled checkout.
