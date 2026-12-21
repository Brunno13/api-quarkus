package br.com.brunno.features.users.infrastructure

import java.io.IOException
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.util.concurrent.Flow

/** Check each batch before the JDK subscriber retains it, even for chunked responses. */
internal class LimitedBodySubscriber(
    private var remaining: Long,
    private val receiver: HttpResponse.BodySubscriber<ByteArray> = HttpResponse.BodySubscribers.ofByteArray(),
) : HttpResponse.BodySubscriber<ByteArray> by receiver {
    private lateinit var subscription: Flow.Subscription

    override fun onSubscribe(subscription: Flow.Subscription) {
        this.subscription = subscription
        receiver.onSubscribe(subscription)
    }

    override fun onNext(item: List<ByteBuffer>) {
        remaining -= item.sumOf { it.remaining().toLong() }
        if (remaining < 0) {
            subscription.cancel()
            receiver.onError(IOException("Storage response exceeded limit"))
        } else {
            receiver.onNext(item)
        }
    }
}
