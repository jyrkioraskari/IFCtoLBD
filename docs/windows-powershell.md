# Run the examples on Windows with PowerShell

Use PowerShell from the repository root unless an example says to change
directory. Install Java 21 for Java examples, Node.js for npm examples, and
Python for Python examples. Check the tool you need before running an example:

```powershell
java -version
node --version
python --version
```

Run the checked [getting-started examples](../examples/getting-started/README.md)
for a conversion whose answer you can compare with the bundled expected result.
That guide includes complete PowerShell commands.

## PowerShell command details

The guides show PowerShell commands beside their Unix shell examples. Use the
PowerShell block in the same guide for a copyable command. The notes below
explain syntax when adapting another command.

Commands such as `java`, `node`, and `python` work in PowerShell with the same
arguments. Use `npm.cmd` for npm examples; it avoids the `npm.ps1` execution
policy error in Windows PowerShell. Use `python -m pip` for pip examples.
Use `./mvnw` in a Unix shell and `.\mvnw.cmd` in PowerShell.
For example, build the converter from the repository root with:

```powershell
.\mvnw.cmd -pl IFCtoLBD -am package -DskipTests
```

Unix examples ending a line in `\` continue on the next line. In PowerShell,
put the command on one line or use a backtick as the **last character** of each
continued line. For example:

```powershell
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar `
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI `
  --url https://example.com/building/ `
  --target_file output.ttl `
  IFCtoLBD/src/main/resources/Duplex_A.ifc
```

Java argument files beginning with `@` need quotes in PowerShell so the `@` is
passed to Java:

```powershell
java -cp IFCtoLBD_MCP/lib/ifctolbd-converter.jar `
  org.linkedbuildingdata.ifc2lbd.IFCtoLBDConverter_CLI `
  '@examples/getting-started/building-inventory/configuration.args'
```

Use PowerShell environment variables instead of Unix inline assignments or
`export`. For an example that needs a particular Python executable:

```powershell
$env:ONECLICK_PYTHON = (Get-Command python).Source
npm.cmd --prefix OneClick start
```

To select a particular JDK for one PowerShell session, set `JAVA_HOME` and
place its `bin` directory first on `PATH`:

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-21'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
java -version
```

For HTTP examples, call `curl.exe` explicitly. In Windows PowerShell,
`curl` can refer to a PowerShell alias with different options. Keep the
multipart `-F` arguments as shown in the HTTP guide:

```powershell
curl.exe --fail-with-body -H 'Accept: text/turtle' `
  -F 'ifcFile=@IFCtoLBD/src/main/resources/Duplex_A.ifc' `
  -F 'profile=properties-opm' `
  -o ifc2lbd.ttl http://127.0.0.1:8080/api/v1/convert
```

If a guide uses a Unix absolute path such as `/path/to/model.ifc`, replace it
with a Windows path, for example `C:\Models\model.ifc`, and quote paths that
contain spaces. Relative `/` separators in repository paths also work with
Java, Node.js, and Python on Windows.
