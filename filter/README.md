# filter

The filter, as one program and its packages: the Java code and native executable in
[`app`](app/README.md), and with `-Pnative,dist` one package per format,
[`dist-deb`](dist-deb/README.md) and [`dist-rpm`](dist-rpm/README.md). It is not a transport and
knows none; it reads and writes the directories Porelo gives it.

- **It takes only its written contract from Porelo**: the generated records of Filter and the `Json` that
  writes them, from `porelo-contracts`. The directory contract and the message format are written down in
  [`doc/filter.md`](../doc/filter.md).
