# dist-deb

The `.deb` package of the filter: it installs the native executable as
`/usr/libexec/porelo/adapters/sluice/adapter`, where Porelo finds its installed adapters, and provides
`porelo-message-filter`, the name Porelo installs a filter by. It packs no code of its
own and builds only with `-Pnative,dist`, so it never packs a binary from an earlier build.

- **Its library floors** (glibc, zlib) are declared in the root `pom.xml` and held to the binary by
  `LinkageIT`, shared with [`dist-rpm`](../dist-rpm/README.md) from `dist-common`.
- **Its maintainer scripts and the feature lock's `tmpfiles.d` file** are shared with the other package from
  `dist-common/package/`: a removal is refused while a task holds the filter, as
  [`doc/filter.md`](../../doc/filter.md#installed-and-removed-alone) says.
