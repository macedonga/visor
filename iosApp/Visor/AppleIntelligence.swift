import Foundation
import VisorCore
#if canImport(FoundationModels)
import FoundationModels

/// The model of Apple Intelligence, for answers without internet.
@available(iOS 26.0, *)
final class AppleIntelligence: NSObject, AppleModel {
    func availability() -> String {
        switch SystemLanguageModel.default.availability {
        case .available: return "ready"
        case .unavailable(.appleIntelligenceNotEnabled): return "off"
        case .unavailable(.modelNotReady): return "preparing"
        default: return ""
        }
    }

    func warm() {
        LanguageModelSession().prewarm()
    }

    func ask(rules: String, question: String, reply: AppleReply) {
        let task = Task {
            do {
                let session = LanguageModelSession(instructions: rules)
                var text = ""
                for try await part in session.streamResponse(to: question) {
                    text = part.content
                    reply.wrote(text: text)
                }
                reply.done(text: text)
            } catch {
                reply.failed(why: error.localizedDescription)
            }
        }
        reply.stop = { task.cancel() }
    }
}
#endif
