export interface LoginRequest {
  username: string
  password: string
}

export interface LoginResponse {
  token: string
  userId: number
  displayName: string
  enterpriseId: number | null
  roles: string[]
}

export interface EnterpriseCustomer {
  id: number
  enterpriseName: string
  creditCode: string
  industry: string
  region: string
  status: string
  createdAt: string
  updatedAt: string
}

export interface ProductPackage {
  id: number
  productCode: string
  productName: string
  description: string
  billingCycle: string
  monthlyPrice: string
  targetCustomerType: string
  status: string
  createdAt: string
}

export interface SalesOrder {
  id: number
  orderNo: string
  enterpriseId: number
  productId: number
  managerId: number
  campaignId: number | null
  quantity: number
  totalAmount: string
  status: string
  orderedAt: string
  updatedAt: string
}

export interface ServiceContract {
  id: number
  contractNo: string
  orderId: number
  enterpriseId: number
  startDate: string
  endDate: string
  amount: string
  status: string
}

export interface ServiceTicket {
  id: number
  ticketNo: string
  enterpriseId: number
  contractId: number | null
  createdBy: number
  assigneeId: number | null
  category: string
  priority: string
  title: string
  description: string
  status: string
  satisfied: boolean
  slaDeadline: string
  resolvedAt: string | null
  createdAt: string
  updatedAt: string
}

export interface CreateEnterprisePayload {
  enterpriseName: string
  creditCode: string
  industry: string
  region: string
}

export interface CreateProductPayload {
  productCode: string
  productName: string
  description: string
  billingCycle: string
  monthlyPrice: number
  targetCustomerType: string
}

export interface CreateOrderPayload {
  enterpriseId: number
  productId: number
  quantity: number
  totalAmount: number
  campaignId?: number | null
}

export interface CreateTicketPayload {
  enterpriseId?: number | null
  contractId?: number | null
  title: string
  description: string
  category: string
  priority: string
}

export type BusinessEntity =
  | EnterpriseCustomer
  | ProductPackage
  | SalesOrder
  | ServiceContract
  | ServiceTicket
