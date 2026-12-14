import { MockBridgeHost } from "./mock-host.js";

/**
 * Single universal loopback WebSocket transport (with ?mock=1 browser dev harness).
 */
export class BridgeTransport {
  constructor() {
    this.listeners = new Set();
    this.ws = null;
    this.mockHost = null;
    this.closedIntentionally = false;
  }

  subscribe(fn) {
    this.listeners.add(fn);
    return () => this.listeners.delete(fn);
  }

  dispatch(msg) {
    for (const fn of this.listeners) {
      fn(msg);
    }
  }

  connect() {
    const params = new URLSearchParams(window.location.search);
    if (params.get("mock") === "1") {
      this.mockHost = new MockBridgeHost((msg) => this.dispatch(msg));
      this.mockHost.connect();
      return;
    }

    const token = params.get("token") || "";
    const proto = window.location.protocol === "https:" ? "wss:" : "ws:";
    const wsUrl = `${proto}//${window.location.host}/ws?token=${encodeURIComponent(token)}`;
    this.ws = new WebSocket(wsUrl);

    this.ws.addEventListener("open", () => {
      this.send("ui.ready", {});
    });

    this.ws.addEventListener("message", (event) => {
      try {
        const msg = JSON.parse(event.data);
        this.dispatch(msg);
      } catch (err) {
        console.error("Invalid bridge message:", err);
      }
    });

    this.ws.addEventListener("close", () => {
      if (!this.closedIntentionally) {
        setTimeout(() => this.connect(), 1500);
      }
    });
  }

  send(type, payload = {}) {
    if (this.mockHost) {
      this.mockHost.send(type, payload);
      return;
    }
    if (this.ws && this.ws.readyState === WebSocket.OPEN) {
      this.ws.send(JSON.stringify({ type, payload }));
    }
  }
}
