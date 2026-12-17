"""Synthetic modern ALL CSVs and signed fake gateway responses; no external calls."""
import base64
import copy
import csv
from datetime import datetime, timedelta
from decimal import Decimal
import hashlib
import io
import json
import re
from types import SimpleNamespace
import unittest
import urllib.error
from urllib.parse import urlsplit

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric import padding

from service import encoded, ServiceError
from test_payments import PaymentFixture
from test_refunds import RefundFixture
from trade_bills import CST, MAX_BYTES, MONEY_FIELDS, SUMMARY_FIELDS, TradeBills, download_bill, parse_bill

HEADERS = '交易时间,公众账号ID,商户号,特约商户号,设备号,微信订单号,商户订单号,用户标识,交易类型,交易状态,付款银行,货币种类,应结订单金额,代金券金额,微信退款单号,商户退款单号,退款金额,充值券退款金额,退款类型,退款状态,商品名称,商户数据包,手续费,费率,订单金额,申请退款金额,费率备注'.split(',')


def payment_row(order='a'*32, moment='2026-10-29 12:00:00'):
    return dict(zip(HEADERS, [moment,'wx'+'a'*16,'190000001','0','','420000000000000000000001',order,'private-openid-not-for-storage','APP','SUCCESS','private-bank-not-for-storage','CNY','15.90','4.00','0','0','0.00','0.00','','','private-product,not-for-storage','private-attach-not-for-storage','0.10','0.60%','19.90','0.00','']))


def refund_row(order='a'*32, moment='2026-10-29 12:00:00', number='portal_refund_001'):
    row = payment_row(order, moment)
    row.update({'交易状态':'REFUND','应结订单金额':'0.00','代金券金额':'0.00','微信退款单号':'500000000000000000000001','商户退款单号':number,'退款金额':'15.90','申请退款金额':'19.90','退款类型':'ORIGINAL','退款状态':'PROCESSING','订单金额':'0.00','手续费':'-0.08'})
    return row


def bill_csv(rows, footer_changes=None):
    stream=io.StringIO(newline=''); writer=csv.writer(stream)
    writer.writerow(HEADERS)
    for row in rows:
        writer.writerow(['`'+row.get(key,'') for key in HEADERS])
    writer.writerow(['总交易单数',*SUMMARY_FIELDS])
    footer = [str(len(rows)),*[format(sum((Decimal(row[key]) for row in rows), Decimal(0)),'.2f') for key in MONEY_FIELDS]]
    for index,value in (footer_changes or {}).items(): footer[index]=value
    writer.writerow(['`'+value for value in footer])
    return ('\ufeff'+stream.getvalue()).encode('utf-8')


class BillParserTests(unittest.TestCase):
    error = PaymentFixture.error

    def test_coupons_refund_acceptance_and_negative_fee_totals_use_exact_cents(self):
        rows, total = parse_bill(bill_csv([payment_row(), refund_row()]), '2026-10-29', '190000001')
        self.assertEqual((1990,1590), (rows[0]['gross_cents'],rows[0]['settled_cents']))
        self.assertEqual((1990,1590,-8), (rows[1]['refund_cents'],rows[1]['refund_settled_cents'],rows[1]['fee_cents']))
        self.assertEqual(2,total['rows']); self.assertEqual(2,total['手续费总金额'])
        self.assertNotIn('private-', json.dumps(rows))

    def test_duplicate_rows_headers_malformed_money_and_summary_mismatch_are_rejected(self):
        self.error('BILL_DUPLICATE',lambda:parse_bill(bill_csv([payment_row(),payment_row()]),'2026-10-29','190000001'))
        self.error('BILL_TOTALS',lambda:parse_bill(bill_csv([payment_row()],{5:'19.91'}),'2026-10-29','190000001'))
        for value in ('NaN','1e3','0.001','-1.00'):
            row=payment_row(); row['订单金额']=value
            raw=bill_csv([payment_row()]).replace(b'`19.90',('`'+value).encode(),1)
            self.error('BILL_FORMAT',lambda:parse_bill(raw,'2026-10-29','190000001'))
        raw=bill_csv([payment_row()]).replace('设备号'.encode(),'商户号'.encode(),1)
        self.error('BILL_FORMAT_UNSUPPORTED',lambda:parse_bill(raw,'2026-10-29','190000001'))

    def test_foreign_merchant_wrong_day_truncated_and_extra_tail_never_compare_clean(self):
        self.error('BILL_IDENTITY',lambda:parse_bill(bill_csv([payment_row()]),'2026-10-29','other-merchant'))
        self.error('BILL_DATE_MISMATCH',lambda:parse_bill(bill_csv([payment_row()]),'2026-10-28','190000001'))
        self.error('BILL_FORMAT',lambda:parse_bill(bill_csv([payment_row()]).split('总交易单数'.encode())[0],'2026-10-29','190000001'))
        self.error('BILL_FORMAT',lambda:parse_bill(bill_csv([payment_row()])+b'private-extra-content\n','2026-10-29','190000001'))


class BillDownloadTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls): PaymentFixture.setUpClass.__func__(cls)
    signed=PaymentFixture.signed
    error=PaymentFixture.error

    def setUp(self):
        from payments import WechatGateway
        self.now=1900000000
        self.gateway=WechatGateway(self.payment_config,clock=lambda:self.now)
        self.raw=bill_csv([payment_row()]); self.calls=[]
        self.metadata={'hash_type':'SHA1','hash_value':hashlib.sha1(self.raw).hexdigest(),'download_url':'https://api.mch.weixin.qq.com/v3/billdownload/file?token=synthetic-token'}

    def test_download_signature_covers_raw_query_and_unsigned_file_is_hash_checked(self):
        def send(request,timeout): self.calls.append(request); return io.BytesIO(self.raw)
        self.gateway.opener=SimpleNamespace(open=send)
        self.assertEqual(self.raw,download_bill(self.gateway,self.metadata))
        request=self.calls[0]; uri=urlsplit(request.full_url)
        auth=dict(re.findall(r'(\w+)="([^"]+)"',request.get_header('Authorization')))
        canonical=('GET\n'+uri.path+'?'+uri.query+'\n'+auth['timestamp']+'\n'+auth['nonce_str']+'\n\n').encode()
        self.merchant.public_key().verify(base64.b64decode(auth['signature']),canonical,padding.PKCS1v15(),hashes.SHA256())

    def test_tampered_oversized_file_and_foreign_or_credentialed_download_urls_are_rejected(self):
        self.gateway.opener=SimpleNamespace(open=lambda *_args,**_kwargs:io.BytesIO(self.raw+b' '))
        self.error('BILL_HASH',lambda:download_bill(self.gateway,self.metadata))
        self.gateway.opener=SimpleNamespace(open=lambda *_args,**_kwargs:io.BytesIO(b'x'*(MAX_BYTES+1)))
        self.error('BILL_TOO_LARGE',lambda:download_bill(self.gateway,self.metadata))
        self.gateway.opener=SimpleNamespace(open=lambda *_args,**_kwargs:self.fail('Unsafe URL reached network'))
        for url in ('http://api.mch.weixin.qq.com/v3/billdownload/file?token=x','https://api.mch.weixin.qq.com.evil.example/v3/billdownload/file?token=x','https://user:secret@api.mch.weixin.qq.com/v3/billdownload/file?token=x','https://api.mch.weixin.qq.com/v3/billdownload/file?token=x#fragment','https://api.mch.weixin.qq.com/v3/pay/transactions/app?token=x'):
            metadata={**self.metadata,'download_url':url}
            self.error('BILL_DOWNLOAD_METADATA',lambda:download_bill(self.gateway,metadata))

    def test_no_statement_and_not_ready_require_verified_error_signatures(self):
        def fail(code,signed=True):
            raw=encoded({'code':code})
            def send(request,timeout):
                raise urllib.error.HTTPError(request.full_url,400,'test',self.signed(raw if signed else b'forged'),io.BytesIO(raw))
            self.gateway.opener=SimpleNamespace(open=send)
        for code,expected in [('NO_STATEMENT_EXIST','BILL_NO_STATEMENT'),('STATEMENT_CREATING','BILL_NOT_READY')]:
            fail(code); self.error(expected,lambda:self.gateway.request('GET','/v3/bill/tradebill?bill_date=2026-10-29&bill_type=ALL'))
        fail('NO_STATEMENT_EXIST',False)
        self.error('PAYMENT_SIGNATURE',lambda:self.gateway.request('GET','/v3/bill/tradebill?bill_date=2026-10-29&bill_type=ALL'))


class TradeBillTests(RefundFixture,unittest.TestCase):
    def setUp(self):
        super().setUp(); self.bills=TradeBills(self.billing)
        self.bill_date=datetime.fromtimestamp(self.now,CST).date().isoformat()
        self.moment=datetime.fromtimestamp(self.now,CST).strftime('%Y-%m-%d %H:%M:%S')

    def provide(self,rows):
        raw=bill_csv(rows)
        metadata={'hash_type':'SHA1','hash_value':hashlib.sha1(raw).hexdigest(),'download_url':'https://api.mch.weixin.qq.com/v3/billdownload/file?token=synthetic-token'}
        def send(request,timeout):
            if '/v3/bill/tradebill?' in request.full_url:
                data=encoded(metadata); response=io.BytesIO(data); response.headers=self.signed(data); return response
            return io.BytesIO(raw)
        self.gateway.opener=SimpleNamespace(open=send)
        if datetime.fromtimestamp(self.now,CST).date().isoformat()==self.bill_date: self.now+=86400

    def test_matching_bill_is_idempotent_preserves_only_financial_facts_and_audits_rechecks(self):
        order=self.paid(); self.provide([payment_row(order['id'],self.moment)])
        first=self.bills.fetch(self.bill_date); again=self.bills.fetch(self.bill_date)
        self.assertTrue(first['matched']); self.assertEqual(first['bill_id'],again['bill_id'])
        with self.app.store.connect() as db:
            self.assertEqual(1,db.execute('SELECT count(*) FROM trade_bills').fetchone()[0])
            self.assertEqual(1,db.execute('SELECT count(*) FROM trade_bill_checks').fetchone()[0])
            stored=str([tuple(row) for row in db.execute('SELECT * FROM trade_bills')])
        for value in ('private-openid','private-bank','private-product','private-attach','synthetic-token',self.token): self.assertNotIn(value,stored)
        self.assertEqual(300,self.app.store.account(self.account)['member_remaining'])

    def test_missed_payment_notification_never_grants_from_csv_and_verified_query_repairs_once(self):
        order=self.create()['order']; self.provide([payment_row(order['id'],self.moment)])
        first=self.bills.fetch(self.bill_date)
        self.assertEqual('UNCONFIRMED_PAYMENT',first['issues'][0]['code'])
        self.assertEqual(0,self.app.store.account(self.account)['member_remaining'])
        transaction=self.transaction(order['id']); transaction['success_time']=datetime.strptime(self.moment,'%Y-%m-%d %H:%M:%S').replace(tzinfo=CST).isoformat()
        self.gateway.query=lambda _:transaction
        self.assertTrue(self.bills.verify(first['bill_id'])['matched'])
        self.assertEqual(0,self.bills.verify(first['bill_id'])['queries'])
        self.assertEqual(300,self.app.store.account(self.account)['member_remaining'])

    def test_external_refund_is_discovered_then_current_verified_query_revokes_entitlement(self):
        order=self.paid(); row=refund_row(order['id'],self.moment)
        self.provide([payment_row(order['id'],self.moment),row]); first=self.bills.fetch(self.bill_date)
        self.assertEqual(300,self.app.store.account(self.account)['member_remaining'])
        def query(number):
            return {'out_refund_no':number,'refund_id':row['微信退款单号'],'out_trade_no':order['id'],'transaction_id':row['微信订单号'],'status':'SUCCESS','create_time':datetime.fromtimestamp(self.now-86400,CST).isoformat(),'success_time':datetime.fromtimestamp(self.now,CST).isoformat(),'amount':{'total':1990,'refund':1990,'payer_total':1590,'payer_refund':1590,'currency':'CNY'}}
        self.gateway.refund_query=query
        self.assertTrue(self.bills.verify(first['bill_id'])['matched'])
        self.assertEqual('REFUNDED',self.billing.order(order['id'])['state'])
        self.assertEqual(0,self.app.store.account(self.account)['member_remaining'])
        self.assertEqual([],self.refund_calls)

    def test_missing_local_payment_unknown_order_and_foreign_app_are_not_silently_matched(self):
        self.paid(); foreign=payment_row('foreign-order',self.moment); foreign['公众账号ID']='wx'+'b'*16
        unknown=payment_row('unknown-sensitive-order',self.moment); unknown['微信订单号']='420000000000000000000002'
        self.provide([foreign,unknown]); report=self.bills.fetch(self.bill_date)
        self.assertEqual(1,report['foreign_rows'])
        self.assertEqual({'UNKNOWN_ORDER','LOCAL_PAYMENT_MISSING'},{i['code'] for i in report['issues']})
        self.assertEqual(0,self.bills.verify(report['bill_id'])['queries'])
        with self.app.store.connect() as db:
            self.assertNotIn('unknown-sensitive-order',db.execute('SELECT items_json FROM trade_bills').fetchone()[0])

    def test_different_app_id_cannot_hide_an_existing_local_order(self):
        order=self.paid(); row=payment_row(order['id'],self.moment); row['公众账号ID']='wx'+'b'*16
        self.provide([row]); report=self.bills.fetch(self.bill_date)
        self.assertIn('IDENTITY_MISMATCH',{i['code'] for i in report['issues']})
        self.assertEqual(0,self.bills.verify(report['bill_id'])['queries'])

    def test_verified_refund_acceptance_date_enables_reverse_comparison_and_cannot_move(self):
        order=self.paid(); refund=self.requested(order); self.refunds.approve(refund['id'])
        receipt=self.receipt(refund['id']); receipt['create_time']=datetime.fromtimestamp(self.now,CST).isoformat()
        self.refunds.settle(receipt,'refund-create-time')
        changed=copy.deepcopy(receipt); changed['create_time']=datetime.fromtimestamp(self.now+60,CST).isoformat()
        self.error('PAYMENT_IDENTITY',lambda:self.refunds.settle(changed,'moved-create-time'))
        self.provide([payment_row(order['id'],self.moment)])
        report=self.bills.fetch(self.bill_date)
        self.assertIn('LOCAL_REFUND_MISSING',{item['code'] for item in report['issues']})

    def test_invalid_date_or_unsigned_metadata_never_downloads_or_changes_entitlements(self):
        self.error('INVALID_BILL_DATE',lambda:self.bills.fetch(self.bill_date))
        self.now+=86400
        self.gateway.opener=SimpleNamespace(open=lambda *_args,**_kwargs:io.BytesIO(b'{}'))
        self.error('PAYMENT_PROVIDER',lambda:self.bills.fetch(self.bill_date))
        self.assertEqual(0,self.app.store.account(self.account)['member_remaining'])

    def test_bill_backup_restore_and_changed_file_revision_preserve_audit_history(self):
        order=self.paid(); row=payment_row(order['id'],self.moment); self.provide([row]); first=self.bills.fetch(self.bill_date)
        row['手续费']='0.09'; self.provide([row]); second=self.bills.fetch(self.bill_date)
        self.assertNotEqual(first['bill_id'],second['bill_id'])
        from ops import backup,restore
        from pathlib import Path
        from payments import Billing
        from service import Store,Config
        root=Path(self.temp.name); target=restore(backup(self.app.config.db,root/'backup'),root/'restored.sqlite3')
        recovered=TradeBills(Billing(Store(Config(target),clock=lambda:self.now),self.gateway,self.billing.product))
        self.assertTrue(recovered.recheck(second['bill_id'])['matched'])
        with recovered.store.connect() as db:
            self.assertEqual(2,db.execute('SELECT count(*) FROM trade_bills').fetchone()[0])
            self.assertEqual(1,db.execute('SELECT count(*) FROM trade_bills WHERE superseded=0').fetchone()[0])


if __name__=='__main__': unittest.main()
