import { World, IWorldOptions, setWorldConstructor } from '@cucumber/cucumber';
import { FleexClient, type ApiResult } from '../../../lib/api-client';

/** BDD 世界对象：一个场景内共享客户端与最近一次建单/提交结果。 */
export class FleexWorld extends World {
  client = new FleexClient();
  createdOrderId?: number;
  submitResult?: ApiResult;

  constructor(options: IWorldOptions) {
    super(options);
  }
}

setWorldConstructor(FleexWorld);
