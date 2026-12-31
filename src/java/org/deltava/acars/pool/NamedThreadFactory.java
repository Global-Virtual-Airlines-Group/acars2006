// Copyright 2026 Global Virtual Airlines Group. All Rights Reserved.
package org.deltava.acars.pool;

import java.util.concurrent.ThreadFactory;

/**
 * A ThreadFactory that creates Threads named after the Runnable they execute.
 * @author Luke
 * @version 13.1
 * @since 13.0
 */

public class NamedThreadFactory implements ThreadFactory {
	private boolean _isVirtual;
	
	/**
	 * Creates the factory.
	 * @param isVirtual TRUE if we create virtual threads, otherwise FALSE
	 */
	public NamedThreadFactory(boolean isVirtual) {
		super();
		_isVirtual = isVirtual;
	}
	
	@Override
	public Thread newThread(Runnable r) {
		Thread.Builder b = _isVirtual ? Thread.ofVirtual() : Thread.ofPlatform(); 
		return b.name(String.format("%s%s", r.toString(), _isVirtual ? "v" :"p")).unstarted(r);
	}
}