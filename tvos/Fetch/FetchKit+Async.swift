import FetchShared

/// What went wrong in a FetchKit call: its message, ready to show.
struct FetchError: LocalizedError {
    let message: String
    var errorDescription: String? { message }
}

/// `async` versions of FetchKit's callbacks. Cancelling the Swift task cancels the Kotlin call.
@MainActor
extension FetchKit {
    func installAddon(link: String) async throws -> AddonSummary {
        try await bridge { completion in self.install(link: link, completion: completion) }
    }

    func loadCatalog(_ catalog: CatalogSummary, skip: Int) async throws -> [MetaSummary] {
        try await bridge { completion in self.catalog(catalog: catalog, skip: Int32(skip), completion: completion) }
    }

    /// Starts a call and waits for its completion. FetchKit completes on the main queue, and a
    /// cancelled call never completes, so cancelling ends the wait here instead.
    private func bridge<T>(_ start: (@escaping (T?, String?) -> Void) -> FetchRequest) async throws -> T {
        let pending = Pending<T>()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<T, Error>) in
                pending.continuation = continuation
                if Task.isCancelled {
                    pending.finish(.failure(CancellationError()))
                    return
                }
                pending.request = start { result, error in
                    if let result {
                        pending.finish(.success(result))
                    } else {
                        pending.finish(.failure(FetchError(message: error ?? "Something went wrong")))
                    }
                }
            }
        } onCancel: {
            DispatchQueue.main.async {
                pending.request?.cancel()
                pending.finish(.failure(CancellationError()))
            }
        }
    }
}

/// One call's continuation, resumed once. Only touched on the main queue.
private final class Pending<T>: @unchecked Sendable {
    var continuation: CheckedContinuation<T, Error>?
    var request: FetchRequest?

    func finish(_ result: Result<T, Error>) {
        guard let continuation else { return }
        self.continuation = nil
        continuation.resume(with: result)
    }
}
