package org.taktik.freehealth.middleware.web

import io.sentry.Sentry
import org.slf4j.LoggerFactory
import org.springframework.beans.TypeMismatchException
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.ErrorResponse
import org.springframework.web.multipart.MultipartException
import org.springframework.web.bind.annotation.ControllerAdvice
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.servlet.HandlerMapping
import org.taktik.connector.technical.exception.MarshallingException
import org.taktik.connector.technical.exception.SoaErrorException
import org.taktik.connector.technical.exception.TechnicalConnectorException
import org.taktik.freehealth.middleware.exception.EmptyBusinessContentException
import org.taktik.freehealth.middleware.exception.IamTokenExchangeException
import org.taktik.freehealth.middleware.exception.MissingKeystoreException
import org.taktik.freehealth.middleware.exception.MissingTokenException
import org.taktik.freehealth.middleware.exception.UnauthorizedException
import org.taktik.freehealth.middleware.exception.UnreadableReplyException
import be.fgov.ehealth.commons.protocol.v2.StatusResponseType
import org.taktik.freehealth.middleware.dto.ExceptionDto
import java.io.EOFException
import java.util.Date
import jakarta.servlet.http.HttpServletRequest
import jakarta.xml.ws.soap.SOAPFaultException

/**
 * Defines custom exception handlers.
 */
@ControllerAdvice
class ExceptionHandlers {
    @ExceptionHandler(TechnicalConnectorException::class)
    fun handleTechnicalConnectorException(request: HttpServletRequest, exception: TechnicalConnectorException) =
            ExceptionDto(exception.category.httpStatus, exception, request.servletPath).toResponseEntity()
                .also { report(request, exception, it) }

    /**
     * SoaErrorException only carries the eHealth status code in its message, while the reason why the platform
     * refused the call sits in the response's statusMessage ("This combination of search criteria is not supported.",
     * "The maxElements paging attribute is too high.", …). Append it so callers get something actionable.
     */
    @ExceptionHandler(SoaErrorException::class)
    fun handleSoaErrorException(request: HttpServletRequest, exception: SoaErrorException) =
            ExceptionDto(
                Date(),
                exception.category.httpStatus.value(),
                exception.category.httpStatus.reasonPhrase,
                listOfNotNull(exception.message, statusMessageOf(exception)).joinToString(" - "),
                request.servletPath
            ).toResponseEntity().also { report(request, exception, it) }

    @ExceptionHandler(MissingKeystoreException::class, MissingTokenException::class, UnauthorizedException::class)
    fun handleUnauthorizedException(request: HttpServletRequest, exception: Exception) =
            ExceptionDto(HttpStatus.UNAUTHORIZED, exception, request.servletPath).toResponseEntity()

    /**
     * MarshallerHelper reads every SOAP response, so this is mostly thrown after the request left. It is an
     * IllegalArgumentException for the connector's own callers, but it must not get that one's 400: a client may read
     * any status below 500 as proof that nothing was sent, and replay an attestation or an invoice batch.
     */
    @ExceptionHandler(MarshallingException::class)
    fun handleMarshallingException(request: HttpServletRequest, exception: MarshallingException) =
            ExceptionDto(HttpStatus.INTERNAL_SERVER_ERROR, exception, request.servletPath).toResponseEntity()
                .also { log.error("Unmarshallable message on ${request.servletPath}", exception) }
                .also { report(request, exception, it) }

    /**
     * The insurer's reply decrypts to nothing. The request left, so 5xx; 502 because the failure is upstream. The body
     * carries the conversation ([ExceptionDto.conversationOf]); the log and Sentry get the message, references only.
     */
    @ExceptionHandler(EmptyBusinessContentException::class)
    fun handleEmptyBusinessContentException(request: HttpServletRequest, exception: EmptyBusinessContentException) =
            ExceptionDto(HttpStatus.BAD_GATEWAY, exception, request.servletPath).toResponseEntity()
                .also { log.warn("Empty business content on ${request.servletPath}: ${exception.message}") }
                .also { report(request, exception, it) }

    /**
     * The insurer's reply could not be read (unseal or JAXB failed on a non-empty content). Same contract as the empty
     * reply: the request left, so 5xx; 502 because the failure is upstream of our client; the body carries the
     * conversation. The cause is logged here with its stack, never in the message (see [UnreadableReplyException]).
     */
    @ExceptionHandler(UnreadableReplyException::class)
    fun handleUnreadableReplyException(request: HttpServletRequest, exception: UnreadableReplyException) =
            ExceptionDto(HttpStatus.BAD_GATEWAY, exception, request.servletPath).toResponseEntity()
                .also { log.warn("Unreadable reply on ${request.servletPath}: ${exception.message}", exception.cause) }
                .also { report(request, exception, it) }

    @ExceptionHandler(IllegalArgumentException::class)
    fun handleIllegalArgumentException(request: HttpServletRequest, exception: IllegalArgumentException) =
            ExceptionDto(HttpStatus.BAD_REQUEST, exception, request.servletPath).toResponseEntity().also {
                log.warn("Bad request on ${request.servletPath}: ${exception.message}", exception)
            }

    @ExceptionHandler(IamTokenExchangeException::class)
    fun handleIamTokenExchangeException(request: HttpServletRequest, exception: IamTokenExchangeException) =
            ExceptionDto(exception.status, exception, request.servletPath).toResponseEntity()
                .also { report(request, exception, it) }

    @ExceptionHandler(SOAPFaultException::class)
    fun handleSoapFaultException(request: HttpServletRequest, exception: SOAPFaultException) =
            ExceptionDto(HttpStatus.BAD_GATEWAY, exception, request.servletPath).toResponseEntity()
                .also { report(request, exception, it) }

    @ExceptionHandler(EOFException::class)
    fun handleEOFException(request: HttpServletRequest, exception: EOFException) = null //Nothing more to do... Connection closed

    @ExceptionHandler(Exception::class)
    fun handleException(request: HttpServletRequest, exception: Exception): ResponseEntity<ExceptionDto> =
            requestFailureStatus(exception)?.let { ExceptionDto(it, exception, request.servletPath).toResponseEntity() }
                ?: ExceptionDto(HttpStatus.INTERNAL_SERVER_ERROR, exception, request.servletPath).toResponseEntity()
                    .also { log.error("Unhandled exception on ${request.servletPath}", exception) }
                    .also { report(request, exception, it) }

    /**
     * The status Spring gives a request it could not bind or route — missing header or parameter, wrong type,
     * unreadable body, unsupported method, unsatisfiable Accept, unknown path. `ErrorMvcAutoConfiguration` is
     * excluded and the handler above catches every Exception, so these all answered 500. They happen before any
     * controller runs, hence before anything is sent: a 4xx says exactly that.
     */
    private fun requestFailureStatus(exception: Exception): HttpStatus? = when (exception) {
        is ErrorResponse -> HttpStatus.resolve(exception.statusCode.value())
        is TypeMismatchException, is HttpMessageNotReadableException, is MultipartException -> HttpStatus.BAD_REQUEST
        else -> null
    }

    /**
     * Sends server errors to Sentry, once each; 4xx are the caller's mistake and stay out. The route is tagged by
     * its template (`/mda/{ssin}`), never by the path that was called, which may carry the SSIN.
     */
    private fun report(request: HttpServletRequest, exception: Exception, response: ResponseEntity<ExceptionDto>) {
        if (!Sentry.isEnabled() || !response.statusCode.is5xxServerError) return
        Sentry.withScope { scope ->
            scope.setTag("route", request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE) as? String ?: "unknown")
            scope.setTag("method", request.method)
            scope.setTag("status", response.statusCode.value().toString())
            Sentry.captureException(exception)
        }
    }

    private fun statusMessageOf(exception: SoaErrorException): String? = try {
        (exception.responseTypeV2 as? StatusResponseType)?.status?.statusMessage
            ?: exception.responseType?.status?.messages?.firstOrNull()?.value
            ?: exception.errorType?.messages?.firstOrNull()?.value
    } catch (e: Exception) {
        null
    }

    companion object {
        private val log = LoggerFactory.getLogger(ExceptionHandlers::class.java)
    }
}
