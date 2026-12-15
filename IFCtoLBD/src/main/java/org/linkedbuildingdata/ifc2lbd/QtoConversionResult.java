package org.linkedbuildingdata.ifc2lbd;

import java.util.Objects;

import org.apache.jena.rdf.model.Model;

/** Legacy conversion and detached QTO evidence from one explicitly requested operation. */
public final class QtoConversionResult implements AutoCloseable {
	private final ConversionResult conversion;
	private final Model quantities;
	private final String status;
	private boolean closed;

	QtoConversionResult(ConversionResult conversion, Model quantities, String status) {
		this.conversion = Objects.requireNonNull(conversion, "conversion");
		this.quantities = Objects.requireNonNull(quantities, "quantities");
		this.status = Objects.requireNonNull(status, "status");
	}

	public ConversionResult getConversion() { requireOpen(); return conversion; }
	public Model getQuantities() { requireOpen(); return quantities; }
	/** complete, incomplete, or failed for the requested sidecar operation. */
	public String getQtoStatus() { return status; }

	@Override public void close() {
		if (closed) return;
		closed = true;
		try { quantities.close(); }
		finally { conversion.close(); }
	}

	private void requireOpen() {
		if (closed) throw new IllegalStateException("QtoConversionResult is closed");
	}
}
