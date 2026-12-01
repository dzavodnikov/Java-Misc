package net.ripe.imt;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.HashSet;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.voltdb.VoltTable;
import org.voltdb.client.Client;
import org.voltdb.client.ClientConfig;
import org.voltdb.client.ClientFactory;
import org.voltdb.client.ClientResponse;
import org.voltdb.client.NoConnectionsException;
import org.voltdb.client.ProcCallException;

import net.ripe.imt.jmrt.IRecord;
import net.ripe.imt.jmrt.MRT;
import net.ripe.imt.jmrt.io.MrtFileReader;
import net.ripe.imt.jmrt.type.IRecordType;

public class VoltDbMrtScan {

    private static final Logger LOG = LoggerFactory.getLogger(VoltDbMrtScan.class);

    private static final Base64.Encoder B64 = Base64.getEncoder();

    private static final long PAGE_SIZE = 100;

    private static VoltTable query(final Client client, final String sql, final Object... params)
            throws NoConnectionsException, IOException, ProcCallException {
        // See: https://stackoverflow.com/a/56966722/
        Object[] procArgs;
        if (params == null || params.length == 0) {
            procArgs = new Object[1];
        } else {
            procArgs = new Object[params.length + 1];
            System.arraycopy(params, 0, procArgs, 1, params.length);
        }
        procArgs[0] = sql;

        final ClientResponse response = client.callProcedure("@AdHoc", procArgs);

        if (response.getStatus() != ClientResponse.SUCCESS) {
            LOG.error("Query failed: {}", response.getStatusString());
            return null;
        }

        final VoltTable[] results = response.getResults();
        if (results.length == 0 || results[0].getRowCount() == 0) {
            LOG.error("No rows found");
            return null;
        }

        final VoltTable res = results[0];
        res.advanceRow();
        return res;
    }

    public static void main(final String[] args) {
        Client client = null;

        MRT.setErrorProcessor(e -> {
            throw new RuntimeException(e);
        });

        try {
            final ClientConfig config = new ClientConfig();
            client = ClientFactory.createClient(config);

            client.createConnection("volt1.ris-hdp.ripe.net");

            final long count = query(client, "SELECT COUNT(*) FROM update").getLong(0);
            LOG.info("Table count is {} rows", count);

            int offset = 0;
            while (offset < count) {
                final VoltTable table = query(client, "SELECT id, mrt FROM update ORDER BY id LIMIT ? OFFSET ?",
                        PAGE_SIZE, offset);
                LOG.debug("Found {} rows", table.getRowCount());
                offset += table.getRowCount();

                final Set<IRecordType> types = new HashSet<>();
                while (table.advanceRow()) {
                    final long id = table.getLong("id");
                    final byte[] mrtRaw = table.getVarbinary("mrt");
                    try (final MrtFileReader mrt = new MrtFileReader(new ByteArrayInputStream(mrtRaw))) {
                        for (IRecord record : mrt) {
                            types.add(record.getType());
                        }
                    } catch (Exception e) {
                        LOG.warn("Error on ID {} with MRT {}",
                                Long.toUnsignedString(id), B64.encodeToString(mrtRaw));
                    }
                }
                LOG.debug("Found types: {}", types);

                LOG.debug("Processed records: {}", offset);
            }
        } catch (IOException | ProcCallException e) {
            LOG.error(e.getMessage());
            e.printStackTrace();
        } finally {
            if (client != null) {
                try {
                    client.close();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
