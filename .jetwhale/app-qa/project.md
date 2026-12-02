# JetWhale dogfooding

The app under test is the desktop demo (`demo/desktop`, app name "JetWhale Demo"), driven through a
sandbox host so a run never touches a developer's own host.

- **Host:** `./gradlew :jetwhale-plugins:semantics:host:runJetWhaleLocal --args="--headless --server-port 5083 --wss-port 5446 --mcp-server-port 7083 --mcp-allow-all-permissions"`. Its MCP server is `http://localhost:7083/sse`.
- **App:** `JETWHALE_DEMO_PORT=5083 JETWHALE_DEMO_DEVICE_NAME=qa-desktop-1 ./gradlew :demo:desktop:run`. The port pins it to the sandbox host with discovery off.
- **Reset:** the state `composeNodesAtTop` puts the Compose nodes tab back at its first item. There is no data to reset; restarting the demo resets everything.
- **Specs:** none beyond the code. The demo screens are in `demo/shared/src/commonMain/kotlin/com/kitakkun/jetwhale/demo/shared/`.
- **Caveats:** the demo also starts an API server on port 8080. When that port is taken, the demo logs it and runs without the server, which nothing here needs.

## Unknowns

- No test accounts or backend exist for the demo.
