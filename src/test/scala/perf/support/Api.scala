package perf.support

import io.gatling.core.Predef._
import io.gatling.core.structure.ChainBuilder
import io.gatling.http.Predef._
import io.gatling.http.request.builder.HttpRequestBuilder

/** Helpers that plug every request and every virtual user into LiveStats. */
object Api {

  /** Records the response time of each request for the live console (OK/KO is counted by SampleAppender). */
  def timed(name: String)(request: HttpRequestBuilder): HttpRequestBuilder =
    request.transformResponse { (response, _) =>
      LiveStats.recordTime(name, response.endTimestamp - response.startTimestamp)
      response
    }

  /**
   * Wraps a user journey: counts the user as active when it starts and done when it ends.
   * exitBlockOnFail: after the first KO the rest of the journey is skipped (no point ordering without a token),
   * but the user is still counted as done.
   */
  def journey(steps: ChainBuilder): ChainBuilder =
    exec { session => LiveStats.userStarted(); session }
      .exitBlockOnFail(steps)
      .exec { session => LiveStats.userDone(); session }
}
