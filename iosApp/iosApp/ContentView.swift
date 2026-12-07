import SwiftUI
import SampleShared

struct ContentView: View {
    @State private var running = false
    @State private var message = "Ready to run the tracing demo."
    @State private var autoStarted = false

    var body: some View {
        VStack(spacing: 16) {
            Button("Run tracing demo") {
                Task { await runDemo() }
            }
            .disabled(running)

            if running {
                ProgressView("Running tracing demo…")
            } else {
                Text(message)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding()
        .task {
            #if DEBUG
            if !autoStarted && ProcessInfo.processInfo.arguments.contains("--run-tracing-demo") {
                autoStarted = true
                await runDemo()
            }
            #endif
        }
    }

    @MainActor
    private func runDemo() async {
        guard !running else { return }
        running = true
        defer { running = false }
        do {
            let result = try await IosTracingDemo().run()
            message = "Completed calls: \(result.completedCalls); work executions: \(result.workExecutions)"
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--run-tracing-demo") {
                NSLog("Tracing demo: %@", message)
            }
            #endif
        } catch {
            message = "Tracing demo error: \(error.localizedDescription)"
            #if DEBUG
            if ProcessInfo.processInfo.arguments.contains("--run-tracing-demo") {
                NSLog("%@", message)
            }
            #endif
        }
    }
}

struct ContentView_Previews: PreviewProvider {
    static var previews: some View {
        ContentView()
    }
}
