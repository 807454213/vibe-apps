import io
import json
from contextlib import redirect_stdout
from datetime import datetime, timedelta
import unittest
from unittest.mock import patch

from bill_jobs import daily, SCHEMA
from billing_ops import bill_preview, main, summary
from service import ServiceError
from test_refunds import RefundFixture
from test_trade_bills import payment_row, refund_row
import test_trade_bills
from trade_bills import CST, TradeBills, date_window


class BillJobTests(RefundFixture, unittest.TestCase):
    provide = test_trade_bills.TradeBillTests.provide

    def setUp(self):
        super().setUp()
        self.bills = TradeBills(self.billing)
        self.bill_date = datetime.fromtimestamp(self.now, CST).date().isoformat()
        self.moment = datetime.fromtimestamp(self.now, CST).strftime('%Y-%m-%d %H:%M:%S')

    def no_statement(self):
        self.gateway.request = lambda *_args: (_ for _ in ()).throw(ServiceError('BILL_NO_STATEMENT',404))

    def test_before_ten_thirty_does_not_fetch_yesterdays_unready_bill(self):
        self.now = int((datetime.fromtimestamp(self.now,CST)+timedelta(days=1)).replace(hour=10,minute=29).timestamp())
        self.gateway.request = lambda *_args: self.fail('Unready bill reached gateway')
        self.assertEqual(0,daily(self.billing,self.bill_date)['days_checked'])

    def test_daily_repairs_missed_payment_by_query_then_avoids_repeated_download(self):
        order = self.create()['order']; self.provide([payment_row(order['id'],self.moment)])
        self.now = int(datetime.fromtimestamp(self.now,CST).replace(hour=11).timestamp())
        transaction = self.transaction(order['id'])
        transaction['success_time'] = datetime.strptime(self.moment,'%Y-%m-%d %H:%M:%S').replace(tzinfo=CST).isoformat()
        self.gateway.query = lambda _: transaction
        result = daily(self.billing,self.bill_date)
        self.assertEqual((1,1,0),(result['days_checked'],result['matched'],result['unresolved_days']))
        self.gateway.request = lambda *_args: self.fail('Completed bill downloaded twice')
        self.assertEqual(0,daily(self.billing,self.bill_date)['days_checked'])
        self.assertEqual(300,self.app.store.account(self.account)['member_remaining'])

    def test_signed_no_statement_is_distinct_from_a_matched_file_and_local_activity_is_a_conflict(self):
        self.now = int((datetime.fromtimestamp(self.now,CST)+timedelta(days=1)).replace(hour=11).timestamp())
        self.no_statement(); result=daily(self.billing,self.bill_date)
        self.assertEqual((0,1),(result['matched'],result['no_statement']))
        with self.app.store.connect() as db:
            self.assertEqual('NO_STATEMENT',db.execute('SELECT state FROM trade_bill_jobs').fetchone()[0])
        previous=self.now; self.now-=86400; self.paid(); self.now=previous+2000
        result=daily(self.billing,self.bill_date)
        self.assertEqual('BILL_MISSING_WITH_LOCAL_RECORDS',result['failures'][0]['code'])
        self.assertEqual(1,summary(self.app.config.db)['bill_job_errors'])

    def test_running_lease_is_honored_and_expired_work_can_resume(self):
        order=self.paid(); self.provide([payment_row(order['id'],self.moment)])
        self.now=int(datetime.fromtimestamp(self.now,CST).replace(hour=11).timestamp())
        with self.app.store.connect() as db:
            db.executescript(SCHEMA)
            db.execute("INSERT INTO trade_bill_jobs VALUES(?,'RUNNING',NULL,1,?,NULL,?,'old-lease')",(self.bill_date,self.now+900,self.now))
        self.assertEqual(0,daily(self.billing,self.bill_date)['days_checked'])
        self.now+=901
        self.assertEqual(1,daily(self.billing,self.bill_date)['matched'])

    def test_expired_unchecked_history_is_not_silently_dropped_but_completed_history_can_age_out(self):
        self.now+=130*86400
        self.error('BILL_HISTORY_EXPIRED',lambda:daily(self.billing,self.bill_date))
        earliest,_=date_window(self.now); day=datetime.strptime(self.bill_date,'%Y-%m-%d').date()
        with self.app.store.connect() as db:
            while day<earliest:
                db.execute("INSERT INTO trade_bill_jobs VALUES(?,'NO_STATEMENT',NULL,1,0,NULL,0,NULL)",(day.isoformat(),))
                day+=timedelta(days=1)
        self.no_statement()
        self.assertEqual(3,daily(self.billing,self.bill_date,limit=3)['no_statement'])

    def test_new_manual_revision_replaces_the_jobs_previous_bill(self):
        order=self.paid(); self.provide([payment_row(order['id'],self.moment)])
        self.now=int(datetime.fromtimestamp(self.now,CST).replace(hour=11).timestamp())
        daily(self.billing,self.bill_date)
        unknown=payment_row('unknown-order',self.moment); unknown['微信订单号']='420000000000000000000002'
        self.provide([payment_row(order['id'],self.moment),unknown]); second=self.bills.fetch(self.bill_date)
        self.assertEqual(1,daily(self.billing,self.bill_date)['days_with_issues'])
        with self.app.store.connect() as db:
            self.assertEqual(second['bill_id'],db.execute('SELECT bill_id FROM trade_bill_jobs').fetchone()[0])

    def test_readonly_reports_are_paginated_and_cli_execution_gate_precedes_loading_keys(self):
        one=payment_row('unknown-one',self.moment); two=payment_row('unknown-two',self.moment); two['微信订单号']='420000000000000000000002'
        self.provide([one,two]); report=self.bills.fetch(self.bill_date)
        first=bill_preview(self.app.config.db,report['bill_id'],limit=1)
        second=bill_preview(self.app.config.db,report['bill_id'],offset=first['report']['next_offset'],limit=1)
        self.assertNotEqual(first['report']['issues'][0]['order_hash'],second['report']['issues'][0]['order_hash'])
        for command,args in [('bill-fetch',[self.bill_date]),('bill-verify',[report['bill_id']]),('bill-daily',['--since',self.bill_date])]:
            with patch('sys.argv',['billing_ops','--database',str(self.app.config.db),command,*args]), patch('billing_ops.load_billing') as load, redirect_stdout(io.StringIO()) as out:
                with self.assertRaises(SystemExit): main()
                self.assertIn('EXECUTION_NOT_CONFIRMED',out.getvalue()); load.assert_not_called()
        with patch('sys.argv',['billing_ops','--database',str(self.app.config.db),'bill-list']),patch('billing_ops.load_billing') as load,redirect_stdout(io.StringIO()) as out:
            main(); load.assert_not_called()
            self.assertEqual(1,len(json.loads(out.getvalue())['bills']))

    def test_failed_first_refund_query_does_not_starve_a_later_missing_refund(self):
        order=self.paid(); rows=[payment_row(order['id'],self.moment)]
        for i in range(2):
            row=refund_row(order['id'],self.moment,'portal-partial-'+str(i))
            row.update({'申请退款金额':'5.00','退款金额':'4.00','微信退款单号':'50000000000000000000000'+str(i)})
            rows.append(row)
        self.provide(rows); report=self.bills.fetch(self.bill_date)
        def query(number):
            if number.endswith('0'): raise ServiceError('PAYMENT_PROVIDER',503)
            return {'out_refund_no':number,'refund_id':rows[2]['微信退款单号'],'out_trade_no':order['id'],'transaction_id':rows[2]['微信订单号'],'status':'SUCCESS','create_time':datetime.fromtimestamp(self.now-86400,CST).isoformat(),'success_time':datetime.fromtimestamp(self.now,CST).isoformat(),'amount':{'total':1990,'refund':500,'payer_total':1590,'payer_refund':400,'currency':'CNY'}}
        self.gateway.refund_query=query
        self.assertEqual(1,len(self.bills.verify(report['bill_id'],limit=1)['failures']))
        self.assertEqual([],self.bills.verify(report['bill_id'],limit=1)['failures'])
        self.assertEqual(500,self.refunds.ledger.info(order['id'])['refunded_cents'])


if __name__=='__main__': unittest.main()
