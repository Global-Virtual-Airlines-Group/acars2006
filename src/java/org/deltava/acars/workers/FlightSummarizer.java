// Copyright 2026 Global Virtual Airlines Group. All Rights Reserved.
package org.deltava.acars.workers;

import java.sql.Connection;
import java.util.concurrent.*;

import org.apache.logging.log4j.Level;
import org.deltava.acars.beans.MessageEnvelope;
import org.deltava.acars.message.SummaryMessage;

import org.deltava.acars.pool.VirtualNamedThreadFactory;

import org.deltava.beans.flight.*;
import org.deltava.beans.system.Prompt;
import org.deltava.beans.testing.CheckRide;
import org.deltava.dao.*;
import org.deltava.dao.acars.SetSummaryQueue;
import org.deltava.dao.http.GetAIAnalysis;

import org.deltava.util.system.SystemData;

import org.gvagroup.ipc.WorkerState;
import org.gvagroup.pool.ConnectionPool;

/**
 * An ACARS Server worker to generate AI flight summaries.
 * @author Luke
 * @version 13.1
 * @since 12.5
 */

public class FlightSummarizer extends Worker {
	
	private ConnectionPool<Connection> _jdbcPool;

	private class SummaryWorker implements Runnable {
		private final ScorePackage _pkg;
		private final CheckRide _cr;
		private final Prompt _p;
		private final int _id;
		
		SummaryWorker(ScorePackage pkg, CheckRide cr, Prompt p) {
			super();
			_p = p;
			_cr = cr;
			_pkg = pkg;
			_id = _pkg.getFlightReport().getDatabaseID(DatabaseID.ACARS);
		}
		
		@Override
		public String toString() {
			return String.format("Summarizer-%d", Integer.valueOf(_id));
		}
		
		@Override
		public void run() {
			
			// Get Claude API key
			String airlineCode = _pkg.getPilot().getAirlineCode();
			String k = SystemData.get(String.format("security.key.claude.%s", airlineCode.toLowerCase()));
			log.info("Generating AI summary for {} Flight {}", airlineCode, Integer.valueOf(_pkg.getID()));
			
			try {
				GetAIAnalysis sdao = new GetAIAnalysis(_pkg);
				sdao.setConnectTimeout(5500);
				sdao.setReadTimeout(47000);
				sdao.setKey(k);
				sdao.setPrompt(_p);
				sdao.addCheckRide(_cr);
				log.info("Calling Claude");
				FlightAnalysis fa = sdao.execute();
				log.log(fa.isError() ? Level.ERROR : Level.INFO, "Claude returned {} in {}ms", fa, Long.valueOf(fa.getGenerationTime()));
				
				// Update Flight Report
				FDRFlightReport ffr = _pkg.getFlightReport();
				ffr.addStatusUpdate(0, HistoryType.SYSTEM, String.format("Generated AI Flight Summary (%dms)", Long.valueOf(fa.getGenerationTime())));
				log.info("Summary for {} Flight Report {} generated in {}ms", airlineCode, Integer.valueOf(_pkg.getID()), Long.valueOf(fa.getGenerationTime()));
				
				// Write to database
				try (Connection c = _jdbcPool.getConnection()) {
					c.setAutoCommit(false);
					SetFlightReport frwdao = new SetFlightReport(c);
					SetSummaryQueue qwdao = new SetSummaryQueue(c);
					frwdao.writeAnalysis(fa, airlineCode);
					frwdao.writeHistory(ffr.getStatusUpdates(), airlineCode);
					qwdao.clear(_id);
					c.commit();
				}
			} catch (Exception e) {
				log.atError().withThrowable(e).log("Error summarizing {} - {}", Integer.valueOf(_pkg.getID()), e.getMessage());
			} finally {
				log.info("{} Complete", toString());
			}
		}
	}
	
	/**
	 * Creates the Worker.
	 */
	public FlightSummarizer() {
		super("Flight Summarizer", 85, FlightSummarizer.class);
	}
	
	@Override
	public void open() {
		super.open();
		_jdbcPool = SystemData.getJDBCPool();
	}

	@Override
	public void run() {
		log.info("Started");
		_status.setStatus(WorkerState.RUNNING);
		try (ExecutorService pool = Executors.newThreadPerTaskExecutor(new VirtualNamedThreadFactory())) {
			while (!Thread.currentThread().isInterrupted()) {
				_status.setMessage("Idle");
				try {
					MessageEnvelope env = SUMMARY_INPUT.poll(30, TimeUnit.SECONDS);
					if (env != null) {
						SummaryMessage msg = (SummaryMessage) env.getMessage();
						CheckRide cr = msg.getCheckRide();
						log.debug("Received AI summary request for Flight {}", Integer.valueOf(msg.getPackage().getID()));
						
						// Get the prompt
						Prompt p = null;
						try (Connection c = _jdbcPool.getConnection()) {
							GetSystemData pdao = new GetSystemData(c);
							p = pdao.getPrompt((cr != null) ? "CRSUMMARY" : "FLIGHTSUMMARY", env.getOwner().getAirlineCode());
						}
						
						// Submit the job
						SummaryWorker w = new SummaryWorker(msg.getPackage(), cr, p);
						pool.submit(w);
					}
				
					_status.complete();
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
				} catch (Exception e) {
					log.atError().withThrowable(e).log(e.getMessage());
				}
			}

			try {
				pool.shutdown();
				pool.awaitTermination(25, TimeUnit.SECONDS);
			} catch (InterruptedException ie) {
				int tasks = pool.shutdownNow().size();
				log.warn("Shutdown timeout - {} tasks running", Integer.valueOf(tasks));
			}
		}
	}
}